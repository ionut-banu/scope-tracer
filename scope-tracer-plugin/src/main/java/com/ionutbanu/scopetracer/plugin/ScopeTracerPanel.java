package com.ionutbanu.scopetracer.plugin;

import com.intellij.ide.BrowserUtil;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.table.JBTable;
import com.ionutbanu.scopetracer.plugin.model.AfterCancel;
import com.ionutbanu.scopetracer.plugin.model.AnalyzerJdkChooser;
import com.ionutbanu.scopetracer.plugin.model.CallSite;
import com.ionutbanu.scopetracer.plugin.model.CallSiteParser;
import com.ionutbanu.scopetracer.plugin.model.HtmlReport;
import com.ionutbanu.scopetracer.plugin.model.LiteralCellRenderer;
import com.ionutbanu.scopetracer.plugin.model.PluginScopeRecord;
import com.ionutbanu.scopetracer.plugin.model.PluginTaskOutcome;
import com.ionutbanu.scopetracer.plugin.model.PluginTaskRecord;
import com.ionutbanu.scopetracer.plugin.model.PluginTraceModel;
import com.ionutbanu.scopetracer.plugin.model.RecordingNotice;
import com.ionutbanu.scopetracer.plugin.model.RepeatedScopesTable;
import com.ionutbanu.scopetracer.plugin.model.ReportAnalysis;
import com.ionutbanu.scopetracer.plugin.model.ReportViews;
import com.ionutbanu.scopetracer.plugin.model.ReportViews.Display;
import com.ionutbanu.scopetracer.plugin.model.ShownReport;
import com.ionutbanu.scopetracer.plugin.model.TaskCallSites;
import com.ionutbanu.scopetracer.plugin.model.TaskCallSites.Lookup;
import com.ionutbanu.scopetracer.plugin.model.TaskClick;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JToolBar;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.HyperlinkEvent;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The Scope Tracer tool window's content: two views of one recording (#62). "Timeline" is the
 * analyzer's own HTML report in an embedded browser ({@link TimelineView}), shown first; "Tasks" is
 * the flat task table, one row per scope header and indented rows per task, with double-click to
 * source. A single click on a task in "Timeline" goes to the same call site (#190), looked up in
 * this panel's own recording by its {@code (scopeId, taskId)}. Without JCEF only "Tasks" is shown.
 * "Open in Browser" opens the same HTML file in the system browser either way. When the recording
 * has repeated scopes (#263), "Tasks" shows a "Repeated scopes" block above the task table, in a
 * vertical splitter: the analyzer's numbers as {@link RepeatedScopesTable} formats them. What is
 * shown is decided by {@link ReportViews}; the temp HTML file is owned by {@link ShownReport} and
 * deleted when the next recording replaces it or this panel is disposed with its content (the
 * project closes).
 */
final class ScopeTracerPanel extends JPanel implements Disposable {

  private static final Logger LOG = Logger.getInstance(ScopeTracerPanel.class);

  /** The "timeline needs JCEF" notice is shown once an IDE session, not once a recording. */
  private static final AtomicBoolean JCEF_NOTICE_SHOWN = new AtomicBoolean();

  private final Project project;
  private final boolean jcefSupported;
  private final TimelineView timeline; // null without JCEF
  private final ShownReport shown = new ShownReport();
  private final JButton openInBrowserButton = new JButton("Open in Browser");
  private final DefaultTableModel tableModel =
      new DefaultTableModel(
          new Object[] {"Scope / Task", "Thread", "Fork Offset", "Duration", "Outcome"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
          return false;
        }
      };
  private final JBTable table = new JBTable(tableModel);

  // Above the "Tasks" table: what the recording lacks (#68), worded by RecordingNotice, and a link
  // to the buffer-tuning section. Hidden when there is nothing to say; replaced with every
  // recording shown. An HTML text pane, so the sentence wraps to the view's width.
  private final JEditorPane recordingNotice = new JEditorPane("text/html", "");

  // The "Repeated scopes" block of "Tasks" (#263): the analyzer's repeatedScopes as
  // RepeatedScopesTable formats them. Not editable, not sortable. A double-click on a task row goes
  // to the row's call site when it has one (#274), and does nothing on any other row. Shown in a
  // vertical splitter above the task table only when
  // the recording has a group; otherwise "Tasks" is the task table alone, as before.
  private final DefaultTableModel repeatedModel =
      new DefaultTableModel(RepeatedScopesTable.COLUMNS.toArray(), 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
          return false;
        }
      };
  private final JBTable repeatedTable = new JBTable(repeatedModel);
  // Parallel to repeatedModel's rows: each row's group flag and tooltip.
  private final List<RepeatedScopesTable.Row> repeatedRows = new ArrayList<>();
  private final JPanel repeatedBlock = new JPanel(new BorderLayout());
  private final JBSplitter tasksSplitter = new JBSplitter(true, 0.35f);
  private final JPanel tasksCenter = new JPanel(new BorderLayout());
  private final JBScrollPane taskTableScroll = new JBScrollPane(table);

  // Parallel to tableModel's rows: the resolved CallSite (or null) behind each row, used for
  // click-to-source navigation. Scope header rows are always null — core never derives
  // scope-level call sites, since TracedScope.open(String) always takes a literal name. Task rows
  // resolve via CallSiteParser.forTask, which prefers the structured call site captured at fork
  // time and falls back to parsing the legacy taskName convention for older recordings.
  private final List<CallSite> rowCallSites = new ArrayList<>();

  // The same call sites by (scopeId, taskId), for a click in "Timeline" (#190). Replaced with the
  // recording shown, on the EDT, so a click is always looked up in this panel's own model.
  private TaskCallSites taskCallSites = TaskCallSites.EMPTY;
  private volatile boolean disposed;

  ScopeTracerPanel(Project project) {
    super(new BorderLayout());
    this.project = project;

    // Names come from the traced program: shown as written, never as HTML (#275).
    table.setDefaultRenderer(Object.class, new LiteralCellRenderer());
    var toolbar = new JToolBar();
    toolbar.setFloatable(false);
    var openButton = new JButton("Open .jfr…");
    openButton.addActionListener(e -> openAndAnalyze());
    toolbar.add(openButton);
    openInBrowserButton.setToolTipText("Open this recording's HTML report in the system browser");
    openInBrowserButton.setEnabled(false);
    openInBrowserButton.addActionListener(e -> openInBrowser());
    toolbar.add(openInBrowserButton);

    table.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() != 2) {
              return;
            }
            var row = table.rowAtPoint(e.getPoint());
            if (row < 0 || row >= rowCallSites.size()) {
              LOG.info("Scope Tracer: double-click at row " + row + " — out of range, ignoring");
              return;
            }
            var callSite = rowCallSites.get(row);
            LOG.info("Scope Tracer: double-click row " + row + " -> " + callSite);
            if (callSite != null) {
              TaskSourceNavigator.navigate(project, table, callSite);
            }
          }
        });

    repeatedTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() != 2) {
              return;
            }
            var row = repeatedTable.rowAtPoint(e.getPoint());
            if (row < 0 || row >= repeatedRows.size()) {
              return;
            }
            var callSite = repeatedRows.get(row).callSite();
            if (callSite != null) {
              TaskSourceNavigator.navigate(project, repeatedTable, callSite);
            }
          }
        });

    add(toolbar, BorderLayout.NORTH);
    recordingNotice.setEditable(false);
    recordingNotice.setOpaque(false);
    recordingNotice.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
    recordingNotice.setFont(UIManager.getFont("Label.font"));
    recordingNotice.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
    recordingNotice.setVisible(false);
    recordingNotice.addHyperlinkListener(
        e -> {
          if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
            BrowserUtil.browse(RecordingNotice.BUFFER_TUNING_URL);
          }
        });
    // The wrapped height depends on the width: lay out again once the width is known.
    recordingNotice.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent e) {
            recordingNotice.revalidate();
          }
        });
    buildRepeatedBlock();
    var tasks = new JPanel(new BorderLayout());
    tasks.add(recordingNotice, BorderLayout.NORTH);
    tasksCenter.add(taskTableScroll, BorderLayout.CENTER);
    tasks.add(tasksCenter, BorderLayout.CENTER);
    // Asked before any JCEF object exists; without JCEF the panel is the table alone, as before.
    jcefSupported = JcefSupport.isSupported();
    if (jcefSupported) {
      timeline = new TimelineView(this, this::timelineTaskClicked);
      var tabs = new JBTabbedPane();
      tabs.addTab("Timeline", timeline.component());
      tabs.addTab("Tasks", tasks);
      tabs.setSelectedIndex(0);
      add(tabs, BorderLayout.CENTER);
    } else {
      timeline = null;
      add(tasks, BorderLayout.CENTER);
    }
  }

  /** Lays out the "Repeated scopes" block: heading, the report's sentence, then the table. */
  private void buildRepeatedBlock() {
    var heading = new JBLabel(RepeatedScopesTable.HEADING);
    heading.putClientProperty("html.disable", Boolean.TRUE);
    heading.setFont(heading.getFont().deriveFont(Font.BOLD));
    var note = new JTextArea(RepeatedScopesTable.NOTE);
    note.setEditable(false);
    note.setFocusable(false);
    note.setOpaque(false);
    note.setLineWrap(true);
    note.setWrapStyleWord(true);
    note.setFont(UIManager.getFont("Label.font"));
    note.setBorder(BorderFactory.createEmptyBorder(2, 0, 4, 0));
    var top = new JPanel(new BorderLayout());
    top.setBorder(BorderFactory.createEmptyBorder(4, 6, 0, 6));
    top.add(heading, BorderLayout.NORTH);
    top.add(note, BorderLayout.CENTER);

    repeatedTable.setRowSorter(null);
    repeatedTable.setAutoCreateRowSorter(false);
    repeatedTable.getTableHeader().setReorderingAllowed(false);
    repeatedTable.setDefaultRenderer(Object.class, new RepeatedCellRenderer());
    repeatedBlock.add(top, BorderLayout.NORTH);
    repeatedBlock.add(new JBScrollPane(repeatedTable), BorderLayout.CENTER);
  }

  /**
   * Plain text only: a name beginning with {@code <html>} is shown as written, never rendered
   * ({@code html.disable}). Group rows are bold, numbers right-aligned, group rows carry the
   * tooltip {@link RepeatedScopesTable} gives them.
   */
  private final class RepeatedCellRenderer extends DefaultTableCellRenderer {
    RepeatedCellRenderer() {
      putClientProperty("html.disable", Boolean.TRUE);
    }

    @Override
    public Component getTableCellRendererComponent(
        JTable cellTable, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
      var component =
          super.getTableCellRendererComponent(cellTable, value, isSelected, hasFocus, row, column);
      var shownRow = row >= 0 && row < repeatedRows.size() ? repeatedRows.get(row) : null;
      boolean group = shownRow != null && shownRow.group();
      setFont(cellTable.getFont().deriveFont(group ? Font.BOLD : Font.PLAIN));
      setHorizontalAlignment(column == 0 ? SwingConstants.LEADING : SwingConstants.TRAILING);
      setToolTipText(shownRow == null ? null : shownRow.tooltip());
      return component;
    }
  }

  /**
   * Fills the "Repeated scopes" block from {@code model} and shows it above the task table, or
   * shows the task table alone when the recording has no group (or an analyzer older than #263
   * wrote the JSON). On the EDT.
   */
  private void showRepeatedScopes(PluginTraceModel model) {
    repeatedModel.setRowCount(0);
    repeatedRows.clear();
    tasksCenter.removeAll();
    if (RepeatedScopesTable.shown(model)) {
      for (var row : RepeatedScopesTable.rows(model.repeatedScopes())) {
        repeatedRows.add(row);
        repeatedModel.addRow(row.cells().toArray());
      }
      tasksSplitter.setFirstComponent(repeatedBlock);
      tasksSplitter.setSecondComponent(taskTableScroll);
      tasksCenter.add(tasksSplitter, BorderLayout.CENTER);
    } else {
      tasksSplitter.setFirstComponent(null);
      tasksSplitter.setSecondComponent(null);
      tasksCenter.add(taskTableScroll, BorderLayout.CENTER);
    }
    tasksCenter.revalidate();
    tasksCenter.repaint();
  }

  /** The content is disposed (its tab or the project closes): delete the temp HTML file shown. */
  @Override
  public void dispose() {
    disposed = true;
    shown.dispose();
  }

  /** A task bar or row clicked in "Timeline" (#190). On the EDT. */
  private void timelineTaskClicked(TaskClick click) {
    // A click queued just before this tab or the project closed goes nowhere.
    if (disposed || project.isDisposed()) {
      return;
    }
    switch (taskCallSites.find(click)) {
      case Lookup.Found found -> {
        LOG.info("Scope Tracer: timeline click " + click + " -> " + found.callSite());
        TaskSourceNavigator.navigate(project, timeline.component(), found.callSite());
      }
      case Lookup.NoCallSite none ->
          ScopeTracerNotifier.notify(
              project,
              "Scope Tracer",
              "Task #"
                  + none.taskId()
                  + (none.taskName() == null || none.taskName().isBlank()
                      ? ""
                      : " (" + StringUtil.escapeXmlEntities(none.taskName()) + ")")
                  + " has no call site to go to.",
              NotificationType.INFORMATION);
      case Lookup.Unknown unknown ->
          LOG.info("Scope Tracer: timeline click " + click + " is not a task of this recording");
    }
  }

  private void openInBrowser() {
    var file = shown.current();
    if (file != null && Files.exists(file)) {
      BrowserUtil.browse(file);
    }
  }

  void openAndAnalyze() {
    var descriptor = FileChooserDescriptorFactory.singleFile().withExtensionFilter("jfr");
    var file = FileChooser.chooseFile(descriptor, project, null);
    if (file == null) {
      return;
    }
    analyzeRecording(Path.of(file.getPath()), null, false);
  }

  /**
   * Analyzes {@code jfrPath} off the EDT and shows the result: the JSON run, then the HTML run
   * (both in this background task, with the runner's timeout and cancellation), then both views
   * replaced on the EDT. {@code deleteAfter} removes the recording once both runs have finished
   * (used for temp recordings made by "Run with Scope Tracer"). The analyzer's JDK is chosen in the
   * same background task, never on the EDT; {@code tracedRunJdk} is the traced run's own JDK, or
   * {@code null}.
   */
  void analyzeRecording(
      Path jfrPath, AnalyzerJdkChooser.@Nullable Candidate tracedRunJdk, boolean deleteAfter) {
    new Task.Backgroundable(project, "Analyzing scope-tracer recording", true) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        try {
          indicator.setText("Choosing a JDK for the analyzer");
          Path javaPath;
          try {
            javaPath = AnalyzerJdkSettings.resolve(project, tracedRunJdk);
          } catch (RuntimeException e) {
            // The analysis does not start: the temp recording goes now, and the catch below
            // reports the failure (or, for a cancel, stays quiet).
            if (deleteAfter) {
              deleteQuietly(jfrPath);
            }
            throw e;
          }
          if (javaPath == null) {
            // The error notification, with "Configure…", is shown; the analysis does not start.
            if (deleteAfter) {
              deleteQuietly(jfrPath);
            }
            return;
          }
          indicator.setText("Analyzing scope-tracer recording");
          show(
              () -> AnalyzerProcessRunner.analyze(jfrPath, javaPath, indicator::isCanceled),
              jfrPath,
              javaPath,
              indicator,
              () -> {
                if (deleteAfter) {
                  deleteQuietly(jfrPath);
                }
              });
        } catch (CancellationException e) {
          // Cancelled from the progress bar, or the project closed: the analyzer is already
          // dead. Not a failure, so no error balloon; the tool window keeps what it showed.
          LOG.info("Scope Tracer: " + e.getMessage());
        } catch (Exception e) {
          var display =
              ReportViews.decide(
                  jcefSupported,
                  new ReportViews.Json.Failed(String.valueOf(e.getMessage())),
                  HtmlReport.NOT_RUN);
          SwingUtilities.invokeLater(() -> apply(null, display));
        }
      }
    }.queue();
  }

  /**
   * Shows a recording whose JSON run has already been done ("Run with Scope Tracer", which reads
   * every recording of a run before deciding which to show, #64): the HTML run, then both views
   * replaced on the EDT. Called on a background thread, inside the caller's task.
   *
   * @throws CancellationException when the HTML run was cancelled.
   */
  void showAnalyzed(
      PluginTraceModel model, Path jfrPath, Path javaPath, ProgressIndicator indicator)
      throws IOException {
    show(() -> model, jfrPath, javaPath, indicator, () -> {});
  }

  private void show(
      ReportAnalysis.JsonRun<PluginTraceModel> json,
      Path jfrPath,
      Path javaPath,
      ProgressIndicator indicator,
      Runnable afterRuns)
      throws IOException {
    var result =
        ReportAnalysis.run(
            json,
            () -> Files.createTempFile("scope-tracer-report-", ".html"),
            html -> {
              indicator.setText("Rendering the scope-tracer timeline");
              AnalyzerProcessRunner.writeHtml(jfrPath, javaPath, html, indicator::isCanceled);
            },
            afterRuns);
    var model = result.trace();
    var display =
        ReportViews.decide(
            jcefSupported, new ReportViews.Json.Parsed(model.scopes().isEmpty()), result.html());
    SwingUtilities.invokeLater(() -> apply(model, display));
  }

  /** Carries out {@link ReportViews}'s decision. On the EDT. */
  private void apply(PluginTraceModel model, Display display) {
    switch (display) {
      case Display.Keep keep -> {
        deleteQuietly(keep.discard());
        if (!project.isDisposed()) {
          showError("Scope Tracer analysis failed", keep.error());
        }
      }
      case Display.Replace replace -> {
        if (!shown.show(replace.htmlFile())) {
          return; // disposed meanwhile; the file has been deleted
        }
        populate(model);
        if (timeline != null) {
          timeline.show(replace.timeline());
        }
        openInBrowserButton.setEnabled(replace.htmlFile() != null);
        if (replace.error() != null) {
          showError("Scope Tracer timeline could not be generated", replace.error());
        }
        for (var notice : replace.notices()) {
          switch (notice) {
            case NO_SCOPES ->
                ScopeTracerNotifier.notify(
                    project,
                    "Scope Tracer",
                    "The recording contains no StructuredTaskScope activity.",
                    NotificationType.INFORMATION);
            case JCEF_NEEDED -> {
              if (JCEF_NOTICE_SHOWN.compareAndSet(false, true)) {
                ScopeTracerNotifier.notify(
                    project,
                    "Scope Tracer",
                    "The timeline needs the IDE's embedded browser (JCEF), which is not available"
                        + " here, so only the task table is shown. Use Open in Browser to see the"
                        + " report's timeline in the system browser.",
                    NotificationType.INFORMATION);
              }
            }
          }
        }
      }
    }
  }

  private static void deleteQuietly(Path file) {
    if (file == null) {
      return;
    }
    try {
      Files.deleteIfExists(file);
    } catch (IOException ignored) {
      // temp file
    }
  }

  private void populate(PluginTraceModel model) {
    showRecordingNotice(RecordingNotice.text(model));
    showRepeatedScopes(model);
    tableModel.setRowCount(0);
    rowCallSites.clear();
    taskCallSites = TaskCallSites.of(model);
    for (PluginScopeRecord scope : model.scopes()) {
      String cancelled = AfterCancel.scope(scope);
      tableModel.addRow(
          new Object[] {
            scope.rowText(), scope.displayOwnerThread(), "", "", cancelled == null ? "" : cancelled
          });
      rowCallSites.add(null);
      for (PluginTaskRecord task : scope.tasks()) {
        tableModel.addRow(
            new Object[] {
              "    #" + task.taskId() + " " + emptyToDash(task.taskName()),
              task.displayThread(),
              formatOffset(scope.openTime(), task.forkTime()),
              formatDuration(task.forkTime(), task.completionTime()),
              formatOutcome(task.outcome(), AfterCancel.task(scope, task, model.recordingEnd()))
            });
        rowCallSites.add(CallSiteParser.forTask(task));
      }
    }
  }

  /**
   * Shows {@code text} with the buffer-tuning link above "Tasks", or hides it for null. On the EDT.
   */
  private void showRecordingNotice(@Nullable String text) {
    if (text == null) {
      recordingNotice.setText("");
      recordingNotice.setVisible(false);
    } else {
      recordingNotice.setText(
          "<html><body>"
              + StringUtil.escapeXmlEntities(text)
              + " <a href=\""
              + RecordingNotice.BUFFER_TUNING_URL
              + "\">JFR buffer tuning</a></body></html>");
      recordingNotice.setCaretPosition(0);
      recordingNotice.setVisible(true);
    }
    recordingNotice.revalidate();
    recordingNotice.repaint();
  }

  private void showError(Exception e) {
    showError("Scope Tracer analysis failed", String.valueOf(e.getMessage()));
  }

  private void showError(String title, String message) {
    NotificationGroupManager.getInstance()
        .getNotificationGroup("Scope Tracer")
        .createNotification(title, message, NotificationType.ERROR)
        .notify(project);
  }

  private static String emptyToDash(String s) {
    return (s == null || s.isBlank()) ? "-" : s;
  }

  private static String formatOffset(Instant scopeOpen, Instant forkTime) {
    if (scopeOpen == null || forkTime == null) {
      return "-";
    }
    return "+" + Duration.between(scopeOpen, forkTime).toMillis() + "ms";
  }

  private static String formatDuration(Instant start, Instant end) {
    if (start == null || end == null) {
      return "-";
    }
    return Duration.between(start, end).toMillis() + "ms";
  }

  /**
   * The task's outcome, then {@code " · "} and its {@link AfterCancel#task} text when it has one.
   */
  private static String formatOutcome(PluginTaskOutcome outcome, @Nullable String afterCancel) {
    String text =
        switch (outcome) {
          case null -> "incomplete";
          case PluginTaskOutcome.Success s -> "success";
          case PluginTaskOutcome.Cancelled c -> "cancelled";
          case PluginTaskOutcome.Failed f -> "failed: " + f.exceptionType();
        };
    return afterCancel == null ? text : text + " \u00b7 " + afterCancel;
  }
}
