package com.ionutbanu.scopetracer.plugin;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.ionutbanu.scopetracer.plugin.model.RecordingNotice;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import javax.swing.BorderFactory;
import javax.swing.JEditorPane;
import javax.swing.UIManager;
import javax.swing.event.HyperlinkEvent;
import org.jetbrains.annotations.Nullable;

/**
 * What the recording lacks (#68), worded by {@link RecordingNotice}, and a link to the
 * buffer-tuning section: at the top of "What to Look At" and of "Tasks". Hidden when there is
 * nothing to say. An HTML text pane, so the sentence wraps to the view's width.
 */
final class RecordingNoticePane extends JEditorPane {

  RecordingNoticePane() {
    super("text/html", "");
    setEditable(false);
    setOpaque(false);
    putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
    setFont(UIManager.getFont("Label.font"));
    setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
    setVisible(false);
    addHyperlinkListener(
        e -> {
          if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
            BrowserUtil.browse(RecordingNotice.BUFFER_TUNING_URL);
          }
        });
    // The wrapped height depends on the width: lay out again once the width is known.
    addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent e) {
            revalidate();
          }
        });
  }

  /** Shows {@code notice} with the buffer-tuning link, or hides the pane for null. On the EDT. */
  void showNotice(@Nullable String notice) {
    if (notice == null) {
      setText("");
      setVisible(false);
    } else {
      setText(
          "<html><body>"
              + StringUtil.escapeXmlEntities(notice)
              + " <a href=\""
              + RecordingNotice.BUFFER_TUNING_URL
              + "\">JFR buffer tuning</a></body></html>");
      setCaretPosition(0);
      setVisible(true);
    }
    revalidate();
    repaint();
  }
}
