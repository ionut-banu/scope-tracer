package com.ionutbanu.scopetracer.plugin.model;

import com.ionutbanu.scopetracer.plugin.model.PluginFinding.FailedButAnswered;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.FailedSameWay;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.HiddenFailure;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.HitDeadline;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.IgnoredCancel;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.Slowest;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.Unfinished;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * The words of one finding in the "What to Look At" tab (#445), shorter than the report's. A cell
 * is plain text with long names and messages cut; a tooltip has the same sentence nearly whole, as
 * HTML in which everything from the recording is escaped.
 *
 * <p>Swing draws a tooltip that starts with {@code <html>} as HTML whatever its component says, and
 * a sentence can start with a task's name, so a tooltip is always HTML and never plain text.
 */
final class FindingWords {

  /** Of a derived name {@code Class#method:line}, what the report shows ({@code RunWords}). */
  private static final Pattern CALLER_NAME = Pattern.compile("[^#\\s]+#([^#\\s:]+:\\d+)");

  private static final Pattern LINE_BREAKS = Pattern.compile("\\R+");

  /**
   * How text from the recording is written.
   *
   * @param maxName the most code points of a name
   * @param maxMessage the most characters of an exception's message
   */
  private record Style(int maxName, int maxMessage, UnaryOperator<String> escape) {}

  private static final Style CELL = new Style(60, 200, UnaryOperator.identity());
  private static final Style TOOLTIP =
      new Style(Integer.MAX_VALUE, 2_000, FindingWords::escapeHtml);

  /** The call sites of findings at which tasks of more than one name were forked. */
  private final Set<CallSite> sharedSites;

  private FindingWords(Set<CallSite> sharedSites) {
    this.sharedSites = sharedSites;
  }

  /** The words for the findings of {@code model}. Reads each of its tasks once. */
  static FindingWords of(PluginTraceModel model) {
    var sites = new HashSet<CallSite>();
    for (var kind : model.kinds()) {
      for (var finding : kind.findings()) {
        var site = recordedCallSite(finding);
        if (site != null) sites.add(site.asExact());
      }
    }
    var shared = new HashSet<CallSite>();
    if (!sites.isEmpty()) {
      Map<CallSite, String> firstNames = new HashMap<>();
      for (var scope : model.scopes()) {
        for (var task : scope.tasks()) {
          if (task.callSite() == null || task.taskName() == null || task.taskName().isBlank()) {
            continue;
          }
          var site = task.callSite().asExact();
          if (!sites.contains(site)) continue;
          var first = firstNames.putIfAbsent(site, task.taskName());
          if (first != null && !first.equals(task.taskName())) shared.add(site);
        }
      }
    }
    return new FindingWords(shared);
  }

  /** The cell of the kind's name. */
  String kind(PluginKind kind) {
    return kind(kind, CELL);
  }

  /** The cell that says what happened. */
  String whatHappened(PluginKind kind, PluginFinding finding) {
    return sentence(kind, finding, CELL);
  }

  /** The row's tooltip, HTML: the kind's name and what happened. */
  String tooltip(PluginKind kind, PluginFinding finding) {
    return "<html><b>"
        + kind(kind, TOOLTIP)
        + "</b><br>"
        + sentence(kind, finding, TOOLTIP)
        + "</html>";
  }

  /**
   * Where the finding's task was forked: the recorded call site, or one parsed from the label as
   * "Tasks" does for older recordings ({@link CallSiteParser}); {@code null} without either.
   */
  static CallSite callSite(PluginFinding finding) {
    var recorded = recordedCallSite(finding);
    return recorded != null ? recorded.asExact() : CallSiteParser.parse(label(finding));
  }

  /** The cell of a call site, {@code Outer$Inner:12}; empty for {@code null}. */
  static String source(CallSite site) {
    if (site == null) return "";
    return singleLine(simpleName(site.className()))
        + (site.line() == null ? "" : ":" + site.line());
  }

  /** {@code 1,474}. */
  static String count(long n) {
    return String.format(Locale.ROOT, "%,d", n);
  }

  /** {@code 1 run} or {@code 1,474 runs}. */
  static String runs(long n) {
    return count(n) + (n == 1 ? " run" : " runs");
  }

  // ---- the sentences

  private String sentence(PluginKind kind, PluginFinding finding, Style style) {
    int n = finding.runs().size();
    String nOfM = count(n) + " of " + runs(kind.runs());
    return switch (finding) {
      case FailedSameWay f -> failedSameWay(kind, f, nOfM, style);
      case IgnoredCancel i ->
          task(i, style) + " kept running after a cancel in " + runs(n) + ", " + after(i);
      case HitDeadline h ->
          nOfM
              + " reached "
              + (h.timeoutNanos() == null || h.timeoutNanos() <= 0
                  ? "a"
                  : "the " + RepeatedScopesTable.duration(h.timeoutNanos()))
              + " deadline"
              + (h.label() == null
                  ? ""
                  : "; most often still running then: "
                      + task(h, style)
                      + " ("
                      + count(h.count())
                      + (h.count() == 1 ? " task)" : " tasks)"));
      case HiddenFailure h -> task(h, style) + " failed in " + nOfM + " and join() did not throw";
      case Unfinished u -> nOfM + (n == 1 ? " is" : " are") + " not shown finishing";
      case Slowest s -> slowest(s, n, style);
      case FailedButAnswered f -> nOfM + " had a task fail and another answer";
    };
  }

  /** Where {@code join()} may not have thrown, a failed task does not make a failed run. */
  private String failedSameWay(PluginKind kind, FailedSameWay f, String nOfM, Style style) {
    boolean throwUnknown = kind.verdicts().getOrDefault("failedThrowUnknown", 0) > 0;
    String failed = nOfM + (throwUnknown ? " had a task fail" : " failed");
    if (f.label() == null) {
      return failed + (throwUnknown ? "," : "") + " with no first failure that can be named";
    }
    return failed
        + (f.runs().size() == 1 ? ": " : " the same way: ")
        + task(f, style)
        + " threw "
        + thrown(f.exceptionType(), f.message(), style);
  }

  /** Any task still running at the end of the recording makes the longest a lower bound. */
  private static String after(IgnoredCancel finding) {
    long longest = 0;
    boolean stillRunning = false;
    for (var after : finding.after()) {
      longest = Math.max(longest, after.nanos());
      stillRunning |= after.stillRunning();
    }
    return (stillRunning ? "at least " : "up to ") + RepeatedScopesTable.duration(longest);
  }

  private String slowest(Slowest s, int n, Style style) {
    String over = " took over " + RepeatedScopesTable.duration(s.overNanos());
    if (n == 1) {
      return "The slowest run"
          + over
          + (s.label() == null ? "" : "; the time came down to " + task(s, style) + " in it");
    }
    return "The "
        + count(n)
        + " slowest runs"
        + over
        + (s.label() == null
            ? ""
            : (s.count() == n ? "; in all " + count(n) : "; in " + count(s.count()) + " of them")
                + " the time came down to "
                + task(s, style));
  }

  // ---- names and text from the recording

  private static String kind(PluginKind kind, Style style) {
    return kind.key() == null || kind.key().isBlank() ? "(unnamed)" : name(kind.key(), style);
  }

  /**
   * The finding's task: its label, or its call site when tasks of several names were forked there,
   * as the label is then only the first of these names.
   */
  private String task(PluginFinding finding, Style style) {
    var site = recordedCallSite(finding);
    if (site != null && sharedSites.contains(site.asExact())) {
      if (site.methodName() == null) return name(simpleName(site.className()), style);
      return name(site.methodName() + (site.line() == null ? "" : ":" + site.line()), style);
    }
    String label = label(finding);
    if (label == null) return "a task";
    var caller = CALLER_NAME.matcher(label);
    return name(caller.matches() ? caller.group(1) : label, style);
  }

  private static String name(String name, Style style) {
    String shown = singleLine(name);
    if (shown.codePointCount(0, shown.length()) > style.maxName()) {
      shown = shown.substring(0, shown.offsetByCodePoints(0, style.maxName() - 1)) + "…";
    }
    return style.escape().apply(shown);
  }

  /** What a task threw, as the report writes it ({@code RunWords.thrown}). */
  private static String thrown(String type, String message, Style style) {
    String thrown =
        type == null || type.isBlank()
            ? "an exception"
            : style.escape().apply(singleLine(simpleName(type)));
    if (message == null || message.isBlank()) return thrown;
    String shown = singleLine(message);
    int max = style.maxMessage();
    if (shown.length() > max) {
      // not between the two halves of a surrogate pair
      int end = Character.isHighSurrogate(shown.charAt(max - 1)) ? max - 1 : max;
      shown = shown.substring(0, end) + "…";
    }
    return thrown + ": \"" + style.escape().apply(shown) + "\"";
  }

  private static String singleLine(String text) {
    return LINE_BREAKS.matcher(text).replaceAll(" ");
  }

  private static String simpleName(String className) {
    return className == null ? "" : className.substring(className.lastIndexOf('.') + 1);
  }

  private static String escapeHtml(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  private static String label(PluginFinding finding) {
    return switch (finding) {
      case FailedSameWay f -> f.label();
      case IgnoredCancel i -> i.label();
      case HitDeadline h -> h.label();
      case HiddenFailure h -> h.label();
      case Slowest s -> s.label();
      case Unfinished u -> null;
      case FailedButAnswered f -> null;
    };
  }

  private static CallSite recordedCallSite(PluginFinding finding) {
    return switch (finding) {
      case FailedSameWay f -> f.callSite();
      case IgnoredCancel i -> i.callSite();
      case HitDeadline h -> h.callSite();
      case HiddenFailure h -> h.callSite();
      case Slowest s -> s.callSite();
      case Unfinished u -> null;
      case FailedButAnswered f -> null;
    };
  }
}
