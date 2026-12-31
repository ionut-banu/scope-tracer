package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;
import java.util.Optional;

/**
 * "Show Run in Timeline" (#445): the script that opens one of a finding's runs in the report on
 * show, and when to run it. A request made before the page has loaded waits for that; only the
 * latest waits, and it is dropped when the page is replaced.
 *
 * <pre>{@code
 * openRun.pageLoading();                                  // a report is being loaded
 * openRun.ask(row.runNumbers()).ifPresent(this::execute); // the button
 * openRun.pageLoaded().ifPresent(this::execute);          // onLoadEnd
 * // execute: executeJavaScript(OpenRun.script(runs, query.inject("msg")), ...)
 * }</pre>
 *
 * Synchronized: the EDT asks and shows, the browser's thread says when a page has loaded.
 */
public final class OpenRun {

  /** What the page sends when it holds none of the runs. No {@link TaskClick}, and always this. */
  public static final String NONE_HELD = "open-run:none-held";

  /** The notification for {@link #NONE_HELD}. */
  public static final String NONE_HELD_TEXT =
      "The report leaves out every run of this row. The notice at the top of the Timeline says why.";

  private enum Page {
    NONE,
    LOADING,
    LOADED
  }

  private Page page = Page.NONE;
  private List<Integer> waiting; // null when no request waits

  /**
   * The script that opens the first of these runs that the page holds, by going to its address, and
   * scrolls to it when the page is there already. When it holds none, as a condensed report may,
   * the address stays and {@code bridgeCall}, a statement that sends the JavaScript string variable
   * {@code msg} to the IDE, sends {@link #NONE_HELD}. The numbers and that message are all that the
   * script holds.
   */
  public static String script(List<Integer> runNumbers, String bridgeCall) {
    return """
    (function() {
      var numbers = %s;
      for (var i = 0; i < numbers.length; i++) {
        var run = document.getElementById('run-' + numbers[i]);
        if (!run) continue;
        location.hash = '#run-' + numbers[i];
        // An address that stays the same does not scroll. In an overview the bar with the link back
        // is above the run
        var top = document.querySelector('.open-run') || run.querySelector('.headline') || run;
        top.scrollIntoView({block: 'nearest'});
        if (top.getBoundingClientRect().top < 0) top.scrollIntoView();
        return;
      }
      var msg = '%s';
      %s
    })();
    """
        .formatted(runNumbers, NONE_HELD, bridgeCall);
  }

  /** A report begins to load, in place of whatever was shown. */
  public synchronized void pageLoading() {
    page = Page.LOADING;
    waiting = null;
  }

  /** No report is shown, or a line of text in its place. */
  public synchronized void noPage() {
    page = Page.NONE;
    waiting = null;
  }

  /** Whether a report is shown, loaded or still loading. */
  public synchronized boolean reportShown() {
    return page != Page.NONE;
  }

  /**
   * A request to open the first held of these runs.
   *
   * @return the runs, when the script is to be run now; empty when it waits for the page to load,
   *     or when there is none.
   */
  public synchronized Optional<List<Integer>> ask(List<Integer> runNumbers) {
    if (page == Page.LOADED) return Optional.of(runNumbers);
    if (page == Page.LOADING) waiting = runNumbers;
    return Optional.empty();
  }

  /**
   * The report has loaded.
   *
   * @return the runs of the request that waited for it, if there is one.
   */
  public synchronized Optional<List<Integer>> pageLoaded() {
    if (page == Page.NONE) return Optional.empty();
    page = Page.LOADED;
    var runs = waiting;
    waiting = null;
    return Optional.ofNullable(runs);
  }
}
