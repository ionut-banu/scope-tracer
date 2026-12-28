package com.ionutbanu.scopetracer.plugin;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil;
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel;
import com.intellij.openapi.roots.ui.configuration.projectRoot.SdkDownload;
import com.intellij.openapi.roots.ui.configuration.projectRoot.SdkDownloadTask;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.util.messages.Topic;
import com.ionutbanu.scopetracer.plugin.model.TracedLaunch;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * "Download JDK…" (#186): the IDE's own JDK download dialog, then the download, then the new JDK in
 * the IDE's SDK table, where {@link AnalyzerJdkSettings} finds it on the next analysis. Only a
 * click starts it, from a notification or from the settings page.
 *
 * <p>The dialog cannot be limited to JDK 27+ without the platform's internal {@code JdkItem}, so
 * the version chosen in it is checked after its OK and before anything is downloaded.
 */
final class AnalyzerJdkDownload {

  static final String ACTION_TEXT = "Download JDK…";

  /** Told on the EDT, on the application's message bus, that a downloaded JDK is registered. */
  @Topic.AppLevel
  static final Topic<Listener> REGISTERED =
      new Topic<>("Scope Tracer: JDK registered", Listener.class, Topic.BroadcastDirection.NONE);

  interface Listener {
    void jdkRegistered();
  }

  private static final Logger LOG = Logger.getInstance(AnalyzerJdkDownload.class);

  /**
   * The click whose dialog or download is under way, in the whole IDE, or {@code null}. A token
   * rather than a flag, so that ending one twice never ends a later one.
   */
  private static final AtomicReference<Object> CURRENT = new AtomicReference<>();

  private AnalyzerJdkDownload() {}

  /** Whether the IDE can download a JDK. Looks up an extension; fetches nothing. */
  static boolean isAvailable() {
    return platformDownload() != null;
  }

  private static @Nullable SdkDownload platformDownload() {
    return SdkDownload.EP_NAME.findFirstSafe(
        download -> download.supportsDownload(JavaSdk.getInstance()));
  }

  /**
   * {@link #start(Project, JComponent)} from a notification of {@code project}; does nothing when
   * that project is closed.
   */
  static boolean start(@Nullable Project project) {
    if (project != null && project.isDisposed()) {
      return false;
    }
    var windows = WindowManager.getInstance();
    var ideFrame = windows.getIdeFrame(project);
    var parent = ideFrame == null ? null : ideFrame.getComponent();
    if (parent == null) {
      var frame = windows.findVisibleFrame();
      parent = frame == null ? null : frame.getRootPane();
    }
    return parent != null && start(project, parent);
  }

  /**
   * Shows the IDE's download dialog and, for a JDK the analyzer can run on, downloads and registers
   * it in the background. On the EDT.
   *
   * @param parent the component the dialog belongs to.
   * @return whether a download was started: not when one is under way already, the dialog was
   *     cancelled, the platform could not fetch its list (it has said so), or the JDK is too old.
   */
  static boolean start(@Nullable Project project, JComponent parent) {
    var download = platformDownload();
    if (download == null) {
      return false;
    }
    var token = new Object();
    if (!CURRENT.compareAndSet(null, token)) {
      ScopeTracerNotifier.notify(
          project,
          "Scope Tracer",
          "A JDK download is already in progress.",
          NotificationType.INFORMATION);
      return false;
    }
    boolean started = false;
    try {
      // The settings dialog's modality when clicked there, so the end of the download reaches it.
      var modality = ModalityState.current();
      var task = choose(download, parent);
      if (task == null || (project != null && project.isDisposed())) {
        return false;
      }
      int major = TracedLaunch.parseJavaMajor(task.getPlannedVersion());
      if (major < TracedLaunch.MIN_JDK_MAJOR) {
        ScopeTracerNotifier.notifyWithJdkActions(
            project,
            "Scope Tracer: JDK not downloaded",
            "You chose "
                + nameOf(task)
                + (major < 0 ? ", whose version could not be read" : ", which is JDK " + major)
                + ". The scope-tracer analyzer needs JDK "
                + TracedLaunch.MIN_JDK_MAJOR
                + " or newer.",
            NotificationType.WARNING);
        return false;
      }
      downloadInBackground(project, task, modality, token);
      started = true;
      return true;
    } finally {
      if (!started) {
        end(token);
      }
    }
  }

  /** The IDE's dialog; {@code null} when it was cancelled or the platform showed an error. */
  private static @Nullable SdkDownloadTask choose(SdkDownload download, JComponent parent) {
    var chosen = new AtomicReference<SdkDownloadTask>();
    try {
      download.showDownloadUI(
          JavaSdk.getInstance(), new ProjectSdksModel(), parent, null, chosen::set);
    } catch (CancellationException e) {
      return null; // the list fetch was cancelled, or preparing the target directory
    }
    return chosen.get();
  }

  private static void downloadInBackground(
      @Nullable Project project, SdkDownloadTask task, ModalityState modality, Object token) {
    // Here on the EDT, where the project was just seen open; once it is disposed this would throw.
    var owner =
        (project == null ? ApplicationManager.getApplication() : project).getService(Owner.class);
    new Task.Backgroundable(project, "Downloading " + nameOf(task), true) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        boolean registering = false;
        try {
          owner.running(indicator);
          indicator.checkCanceled();
          task.doDownload(indicator);
          indicator.checkCanceled();
          // The platform created the directory, empty, before the download: drop what the IDE's
          // file system remembers of it, or the JDK is registered without its classes.
          VfsUtil.markDirtyAndRefresh(false, true, true, Path.of(task.getPlannedHomeDir()));
          indicator.checkCanceled();
          registering = true;
          ApplicationManager.getApplication()
              .invokeLater(
                  () -> {
                    try {
                      if (!indicator.isCanceled() && !owner.disposed) {
                        register(project, task);
                      }
                    } finally {
                      end(token);
                    }
                  },
                  modality);
        } catch (CancellationException e) {
          // Cancelled from the progress bar, or the project closed: not a failure.
          LOG.info("Scope Tracer: the JDK download was cancelled");
        } catch (Exception e) {
          // Not only IOException: the platform reports a bad checksum as a RuntimeException.
          if (!indicator.isCanceled()) {
            failed(project, task, e);
          }
        } finally {
          owner.running = null;
          if (!registering) {
            end(token);
          }
        }
      }

      @Override
      public void onCancel() {
        end(token); // cancelled before run() was called
      }
    }.queue();
  }

  private static void failed(@Nullable Project project, SdkDownloadTask task, Exception e) {
    LOG.warn("Scope Tracer: could not download " + nameOf(task), e);
    var message = e.getMessage();
    ScopeTracerNotifier.notifyWithJdkActions(
        project,
        "Scope Tracer: JDK download failed",
        "Could not download "
            + nameOf(task)
            + ": "
            + (message == null || message.isBlank() ? e.toString() : message),
        NotificationType.ERROR);
  }

  /** Adds the downloaded JDK to the IDE's SDK table and to nothing else. On the EDT. */
  private static void register(@Nullable Project project, SdkDownloadTask task) {
    var home = task.getPlannedHomeDir();
    var sdk = registeredAt(home);
    if (sdk == null) {
      sdk = SdkConfigurationUtil.createAndAddSDK(home, JavaSdk.getInstance());
    }
    if (sdk == null) {
      ScopeTracerNotifier.notifyWithJdkActions(
          project,
          "Scope Tracer: JDK not registered",
          nameOf(task)
              + " was downloaded to "
              + home
              + ", but the IDE could not register it. Add it in Project Structure → SDKs.",
          NotificationType.ERROR);
      return;
    }
    ScopeTracerNotifier.notify(
        project,
        "Scope Tracer: JDK downloaded",
        sdk.getName()
            + " is now registered in the IDE and can run the analyzer. Run the Scope Tracer action"
            + " again to use it.",
        NotificationType.INFORMATION);
    ApplicationManager.getApplication().getMessageBus().syncPublisher(REGISTERED).jdkRegistered();
  }

  /** The platform may offer a JDK that is on disk already, and that one may be registered too. */
  private static @Nullable Sdk registeredAt(String home) {
    return AnalyzerJdkSettings.registeredJdks().stream()
        .filter(sdk -> FileUtil.pathsEqual(sdk.getHomePath(), home))
        .findFirst()
        .orElse(null);
  }

  private static String nameOf(SdkDownloadTask task) {
    var product = task.getProductName();
    return product == null ? task.getSuggestedSdkName() : product;
  }

  private static void end(Object token) {
    CURRENT.compareAndSet(token, null);
  }

  /**
   * Cancels the running download when what it belongs to goes away: its project closes (the
   * platform ties a background task's indicator to the application, not to its project), or the
   * plugin is unloaded. A download with no project belongs to the application.
   */
  @Service({Service.Level.APP, Service.Level.PROJECT})
  static final class Owner implements Disposable {

    private volatile boolean disposed;
    private volatile @Nullable ProgressIndicator running;

    /** Sets before it checks, and {@link #dispose} the other way round, so neither misses. */
    private void running(ProgressIndicator indicator) {
      running = indicator;
      if (disposed) {
        indicator.cancel();
      }
    }

    @Override
    public void dispose() {
      disposed = true;
      var indicator = running;
      if (indicator != null) {
        indicator.cancel();
      }
    }
  }
}
