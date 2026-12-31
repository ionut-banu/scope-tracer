package com.ionutbanu.scopetracer.plugin;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.ionutbanu.scopetracer.plugin.model.FindingsTable;
import com.ionutbanu.scopetracer.plugin.model.FindingsTableModel;
import com.ionutbanu.scopetracer.plugin.model.LiteralCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The "What to Look At" tab (#445): one row per finding, as {@link FindingsTable} words them.
 * Double-click or Enter goes to a row's call site through {@link TaskSourceNavigator}; "Show Run in
 * Timeline", a button and the entry of the rows' popup menu, hands the numbers of the row's runs to
 * {@code openRun}. Without JCEF there is no "Timeline", so neither exists.
 */
final class FindingsView {

  private static final String SHOW_RUN = "Show Run in Timeline";
  private static final String GO_TO_SOURCE = "scopeTracer.goToSource";

  private final Project project;
  private final @Nullable Consumer<List<Integer>> openRun;
  private final BooleanSupplier reportShown;
  private final JPanel root = new JPanel(new BorderLayout());
  private final RecordingNoticePane notice = new RecordingNoticePane();
  private final JBLabel line = new JBLabel(FindingsTable.NO_RECORDING.line());
  private final JButton showRun = new JButton(SHOW_RUN);
  private final FindingsTableModel rows = new FindingsTableModel();
  private final JBTable table = new JBTable(rows);

  /**
   * @param openRun opens the first held of the runs with these numbers in "Timeline"; {@code null}
   *     without JCEF
   * @param reportShown whether "Timeline" shows a report
   */
  FindingsView(
      Project project, @Nullable Consumer<List<Integer>> openRun, BooleanSupplier reportShown) {
    this.project = project;
    this.openRun = openRun;
    this.reportShown = reportShown;
    buildTable();

    var top = new JPanel(new BorderLayout(JBUI.scale(8), 0));
    top.setBorder(JBUI.Borders.empty(4, 6));
    top.add(line, BorderLayout.CENTER);
    if (openRun != null) {
      showRun.addActionListener(e -> openSelectedRun());
      top.add(showRun, BorderLayout.EAST);
      installPopupMenu();
    }
    var header = new JPanel(new BorderLayout());
    header.add(notice, BorderLayout.NORTH);
    header.add(top, BorderLayout.CENTER);
    root.add(header, BorderLayout.NORTH);
    root.add(new JBScrollPane(table), BorderLayout.CENTER);
    updateShowRun();
  }

  JComponent component() {
    return root;
  }

  /** Replaces everything the tab shows. On the EDT. */
  void show(FindingsTable findings, @Nullable String recordingNotice) {
    notice.showNotice(recordingNotice);
    line.setText(findings.line());
    rows.setRows(findings.rows());
    updateShowRun();
  }

  /** The selection, or what "Timeline" shows, has changed. On the EDT. */
  void updateShowRun() {
    showRun.setEnabled(canOpenRun());
  }

  private void buildTable() {
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setAutoCreateRowSorter(false);
    table.setRowSorter(null);
    table.getTableHeader().setReorderingAllowed(false);
    table.setDefaultRenderer(Object.class, new Renderer());
    table.getAccessibleContext().setAccessibleName("What to look at");
    table.getEmptyText().setText(""); // the line above says why there is no row
    var columns = table.getColumnModel();
    columns.getColumn(0).setPreferredWidth(JBUI.scale(150));
    columns.getColumn(1).setPreferredWidth(JBUI.scale(700));
    columns.getColumn(2).setPreferredWidth(JBUI.scale(170));
    table.getSelectionModel().addListSelectionListener(e -> updateShowRun());
    table.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2 && e.getButton() == MouseEvent.BUTTON1) {
              goToSource(rows.row(table.rowAtPoint(e.getPoint())));
            }
          }
        });
    // In place of the table's own Enter, which moves the selection down
    table
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), GO_TO_SOURCE);
    table
        .getActionMap()
        .put(
            GO_TO_SOURCE,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                goToSource(selected());
              }
            });
  }

  private void installPopupMenu() {
    var action =
        new DumbAwareAction(SHOW_RUN) {
          @Override
          public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
          }

          @Override
          public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabled(canOpenRun());
          }

          @Override
          public void actionPerformed(@NotNull AnActionEvent e) {
            openSelectedRun();
          }
        };
    PopupHandler.installRowSelectionTablePopup(
        table, new DefaultActionGroup(action), "ScopeTracerFindings");
  }

  private FindingsTable.Row selected() {
    return rows.row(table.getSelectedRow());
  }

  private boolean canOpenRun() {
    return FindingsTable.canOpenRun(selected(), reportShown.getAsBoolean());
  }

  private void openSelectedRun() {
    if (openRun != null && canOpenRun()) {
      openRun.accept(selected().runNumbers());
    }
  }

  private void goToSource(FindingsTable.@Nullable Row row) {
    if (row != null && row.callSite() != null) {
      TaskSourceNavigator.navigate(project, table, row.callSite());
    }
  }

  /** Plain text in every cell, the row's tooltip, and the muted colour for what is no problem. */
  private final class Renderer extends LiteralCellRenderer {
    @Override
    public Component getTableCellRendererComponent(
        JTable cellTable, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
      super.getTableCellRendererComponent(cellTable, value, isSelected, hasFocus, row, column);
      var shown = rows.row(row);
      setToolTipText(shown == null ? null : shown.tooltip());
      if (!isSelected) {
        setForeground(
            shown == null || shown.problem()
                ? cellTable.getForeground()
                : UIUtil.getContextHelpForeground());
      }
      return this;
    }
  }
}
