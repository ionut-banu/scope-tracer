package com.ionutbanu.scopetracer.plugin;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.Nullable;

/**
 * Shows balloon notifications in the "Scope Tracer" notification group. A notification's content is
 * HTML, so it is escaped here, once: callers pass plain text, which may hold a path, a message or a
 * configuration name with {@code <} or {@code &} in it, and a {@code \n} becomes a line break.
 */
final class ScopeTracerNotifier {

  private ScopeTracerNotifier() {}

  static void notify(
      @Nullable Project project, String title, String content, NotificationType type) {
    create(title, content, type).notify(project);
  }

  /** A notification with a "Configure…" action that opens Settings → Tools → Scope Tracer. */
  static void notifyWithConfigure(
      Project project, String title, String content, NotificationType type) {
    create(title, content, type).addAction(configure(project)).notify(project);
  }

  /**
   * A notification with "Download JDK…", when the IDE can download one (#186), and "Configure…".
   * The first stays usable until a download has started, so a cancelled dialog can be opened again.
   */
  static void notifyWithJdkActions(
      @Nullable Project project, String title, String content, NotificationType type) {
    var notification = create(title, content, type);
    if (AnalyzerJdkDownload.isAvailable()) {
      notification.addAction(
          NotificationAction.create(
              AnalyzerJdkDownload.ACTION_TEXT,
              (event, shown) -> {
                if (AnalyzerJdkDownload.start(project)) {
                  shown.expire();
                }
              }));
    }
    notification.addAction(configure(project)).notify(project);
  }

  private static NotificationAction configure(@Nullable Project project) {
    return NotificationAction.createSimpleExpiring(
        "Configure…", () -> AnalyzerJdkSettings.openSettings(project));
  }

  private static Notification create(String title, String content, NotificationType type) {
    return NotificationGroupManager.getInstance()
        .getNotificationGroup("Scope Tracer")
        .createNotification(
            title, StringUtil.escapeXmlEntities(content).replace("\n", "<br>"), type);
  }
}
