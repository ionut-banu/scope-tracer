package com.ionutbanu.scopetracer.plugin.model;

import javax.swing.table.DefaultTableCellRenderer;

/**
 * A table cell renderer that shows every value as literal text. Swing renders a {@code JLabel}
 * text that begins with {@code <html>} as HTML; a name from a traced program must never be, so
 * {@code html.disable} is set (#275).
 *
 * <pre>{@code
 * table.setDefaultRenderer(Object.class, new LiteralCellRenderer());
 * }</pre>
 */
public class LiteralCellRenderer extends DefaultTableCellRenderer {
  public LiteralCellRenderer() {
    putClientProperty("html.disable", Boolean.TRUE);
  }
}
