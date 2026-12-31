package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * CLI entry point for the scope-tracer analyzer.
 *
 * <p>Usage: {@code analyzer <input.jfr> <output> [--format=json] [--slow-cancel=<duration>]
 * [--max-scopes=<n>|unlimited] [--verbose]}
 *
 * <pre>{@code
 * java --enable-preview -jar scope-tracer-analyzer-<v>-executable.jar myapp.jfr report.html
 * }</pre>
 *
 * <p>By default the output is an HTML report. Passing {@code --format=json} writes the {@link
 * TraceModelJson} representation instead — intended for external tools (e.g. an IDE plugin) that
 * want the parsed trace without loading any scope-tracer classes in-process. Options may come
 * before, between or after the two positional arguments, each at most once. An argument that starts
 * with {@code -} (other than {@code -} alone) is an option, so an input path that starts with one
 * is written {@code ./-name.jfr}.
 *
 * <p>Output:
 *
 * <ul>
 *   <li>{@code stdout} is the one line {@code Report written to <absolute output path>}, or the
 *       usage for {@code -h} / {@code --help}. Nothing else is printed there. The path is printed
 *       as it is unless it holds a control, format or similar character other than a backslash;
 *       then it is escaped like the stderr lines.
 *   <li>{@code stderr} holds errors (one {@code analyzer: ...} line, or the usage on exit 1) and
 *       warnings a user can act on, printed after the report is written, one line each starting
 *       {@code analyzer: warning: }: events missing from the recording, scopes and tasks that had
 *       not finished when it was written (a line each), a recording with no scope-tracer events,
 *       one whose scope-tracer events all lack their {@code ScopeOpened}, and one for a recording
 *       that opens a {@code scopeId} more than once (recordings of several JVMs concatenated). A
 *       warning does not change the exit code. Every line is one line: paths and messages in it are
 *       escaped ({@code \n} for a line feed, {@code \\} for a backslash), and messages are cut at
 *       1,000 characters.
 *   <li>The library's SLF4J output is hidden. {@code --verbose} prints it on {@code stderr} at
 *       DEBUG and above, with its level and logger name, and adds the stack trace after the error
 *       line of a run that exits 3 or 4. {@code --verbose} is the only switch: no system property
 *       or environment variable turns diagnostics on, Logback's own {@code logback.*} and SLF4J's
 *       own {@code slf4j.*} properties included (they are removed before logging starts).
 * </ul>
 *
 * <p>{@code --slow-cancel=<duration>} (#251) sets how long a task may keep running after its scope
 * was cancelled before the report marks it slow and the CLI says so: a duration in JFR's syntax
 * ({@code 500ms}, {@code 2s}, {@code 1m}; units {@code ns us ms s m h d}, required, positive), 100
 * ms when not given. A malformed or zero duration is a wrong argument, exit 1. The summary is one
 * more {@code analyzer: warning:} line, so the exit code never changes.
 *
 * <p>{@code --max-scopes=<n>} (#117) sets the number of scopes, nested ones included, above which
 * the HTML report of a recording of more than 12 runs (a run is a root scope and every scope under
 * it) holds a selection of the runs and no embedded trace; {@value HtmlRenderer#DEFAULT_MAX_SCOPES}
 * when not given. It changes nothing for a recording of 12 runs or fewer ({@link HtmlRenderer}).
 * {@code n} is a whole number from 1 (digits only), and {@code unlimited} holds every run however
 * large the file gets. Anything else is a wrong argument, exit 1. {@code --format=json} always
 * holds every scope and ignores it. A report that leaves runs out adds one {@code analyzer:
 * warning:} line that says how many it holds, so the exit code never changes.
 *
 * <p>Exit codes:
 *
 * <ul>
 *   <li>{@code 0} — success.
 *   <li>{@code 1} — wrong arguments (usage printed to {@code stderr}).
 *   <li>{@code 2} — a file or directory was not found: the input, or the directory the output goes
 *       in.
 *   <li>{@code 3} — an I/O error from the JDK while reading or writing: input that is not a JFR
 *       recording or is cut short in its header (a text file, an empty file), an input that is a
 *       directory, and an output that cannot be written (it is a directory, or not writable).
 *   <li>{@code 4} — the JDK's JFR parser threw on content it had started to read, such as a
 *       recording cut short inside a chunk.
 * </ul>
 *
 * <p>Which of 3 and 4 a damaged recording gets depends on where the damage is and on {@code
 * jdk.jfr.consumer.RecordingFile}, not on this project, so a script should treat 3 and 4 alike as
 * "the recording could not be read". The codes are stable from 0.4.0: a later change to one needs a
 * dated entry in {@code _docs/decisions.md} and a CHANGELOG "Changed" line. Nothing after the
 * {@code Report written} line can change the exit code.
 *
 * <p>CLI-facing messages go to {@code stderr}/{@code stdout} through the streams {@link #run} is
 * given; library code in {@link JfrParser} and {@link HtmlRenderer} uses SLF4J. The {@code
 * -executable} jar configures Logback from a configuration entry that only that jar contains; the
 * plain library jar configures no logging and does not need Logback.
 */
public final class AnalyzerMain {

  static final String USAGE =
      "Usage: analyzer <input.jfr> <output> [--format=json] [--slow-cancel=<duration>]"
          + " [--max-scopes=<n>|unlimited] [--verbose]";

  /** The option that sets the threshold of the slow-cancel call-out (#251). */
  static final String SLOW_CANCEL_OPTION = "--slow-cancel=";

  /**
   * The option that sets the number of scopes above which an overview may leave runs out (#117).
   */
  static final String MAX_SCOPES_OPTION = "--max-scopes=";

  static final String WARNING = "analyzer: warning: ";

  static final String BUFFER_TUNING_URL =
      "https://github.com/ionut-banu/scope-tracer/blob/main/docs/jfr-events.md"
          + "#high-volume-recordings-jfr-buffer-tuning";

  /**
   * Read by the {@code -executable} jar's Logback configuration as the root level. {@link #main}
   * sets it before the first logger is created, every time, so a value given with {@code -D} is
   * replaced and cannot turn diagnostics on.
   */
  static final String LOG_LEVEL_PROPERTY = "scopetracer.analyzer.cli.logLevel";

  private AnalyzerMain() {}

  public static void main(String[] args) {
    boolean verbose = parse(args) instanceof Arguments.Analyze analyze && analyze.verbose();
    configureLogging(verbose);
    System.exit(run(args, System.out, System.err));
  }

  /**
   * Fixes the CLI's logging before the first logger is created, so that {@code --verbose} is the
   * only switch. Logback reads its own system properties when it starts: {@code
   * logback.configurationFile} would replace the jar's {@code logback.xml} (another level, stdout),
   * and {@code logback.debug} or {@code logback.statusListenerClass} print Logback's status lines
   * on stdout. SLF4J's own {@code slf4j.internal.verbosity} and {@code slf4j.provider} print its
   * bootstrap lines on stderr. Every {@code logback.*} and {@code slf4j.*} property is therefore
   * removed, whether it came from {@code -D} or {@code JAVA_TOOL_OPTIONS}, and {@link
   * #LOG_LEVEL_PROPERTY} is always set. In the executable jar {@code logback.configurationFile} is
   * then set to the jar's own configuration entry, so that a {@code logback.xml} or {@code
   * logback-test.xml} placed ahead of it on the class path (#144) is not read either. Called only
   * from {@link #main}: a program that calls {@link #run} or the library keeps its own logging.
   */
  static void configureLogging(boolean verbose) {
    for (String name : System.getProperties().stringPropertyNames()) {
      if (name.startsWith("logback.") || name.startsWith("slf4j.")) System.clearProperty(name);
    }
    System.setProperty(LOG_LEVEL_PROPERTY, verbose ? "DEBUG" : "OFF");
    String config = cliLogbackConfiguration(AnalyzerMain.class.getResource("AnalyzerMain.class"));
    if (config != null) System.setProperty("logback.configurationFile", config);
  }

  /** The entry of the CLI jar that holds its Logback configuration; not found by name search. */
  static final String CLI_LOGBACK_ENTRY = "scopetracer-cli-logback.xml";

  /**
   * The URL of the CLI's own Logback configuration, given where {@code AnalyzerMain.class} was
   * loaded from, or {@code null} when it was not loaded from a jar that carries one (the plain
   * library jar, or a class directory): then Logback is left as the host configured it. Pointing
   * Logback at this exact entry, instead of leaving it to search the class path for {@code
   * logback.xml}, is what keeps a configuration file placed ahead of the jar on the class path from
   * being read.
   */
  static String cliLogbackConfiguration(java.net.URL mainClass) {
    if (mainClass == null || !"jar".equals(mainClass.getProtocol())) return null;
    String url = mainClass.toExternalForm();
    int bang = url.indexOf("!/");
    if (bang < 0) return null;
    String config = url.substring(0, bang + 2) + CLI_LOGBACK_ENTRY;
    try (var in = java.net.URI.create(config).toURL().openStream()) {
      return config;
    } catch (java.io.IOException | RuntimeException e) {
      return null;
    }
  }

  /**
   * Run the analyzer with the given arguments and return an exit code instead of calling {@link
   * System#exit}. Exposed for testing; the {@link #main(String[])} entry point delegates here.
   */
  static int run(String[] args, PrintStream out, PrintStream err) {
    return run(args, out, err, AnalyzerMain::warnings);
  }

  /** The step that runs after the report is written; a seam so a test can make it throw. */
  @FunctionalInterface
  interface PostReport {
    List<String> lines(Path jfr, TraceModel model, long eventsWhenEmpty) throws Exception;
  }

  static int run(String[] args, PrintStream out, PrintStream err, PostReport postReport) {
    return switch (parse(args)) {
      case Arguments.Help() -> {
        out.println(USAGE);
        yield 0;
      }
      case Arguments.Wrong() -> {
        err.println(USAGE);
        yield 1;
      }
      case Arguments.Analyze analyze -> analyze(analyze, out, err, postReport);
    };
  }

  private static int analyze(
      Arguments.Analyze args, PrintStream out, PrintStream err, PostReport postReport) {
    var jfr = Path.of(args.input());
    var output = Path.of(args.output());

    if (!Files.exists(jfr)) {
      err.println("analyzer: input.jfr not found: " + CliText.escape(jfr.toString()));
      return 2;
    }

    JfrParser.Parsed parsed;
    HtmlRenderer.Report report = null; // stays so with --format=json
    try {
      parsed = JfrParser.parseCounting(jfr);
      var model = parsed.model();
      if (!args.json()) {
        report = HtmlRenderer.report(model, args.slowCancelOrDefault(), args.maxScopesOrDefault());
      }
      Files.writeString(
          output,
          report == null
              ? TraceModelJson.toJson(model, args.slowCancelOrDefault())
              : report.html());
      out.println("Report written to " + CliText.stdoutPath(output.toAbsolutePath().toString()));
    } catch (NoSuchFileException e) {
      err.println(errorLine(jfr, e));
      return 2;
    } catch (IOException e) {
      err.println(errorLine(jfr, e));
      if (args.verbose()) e.printStackTrace(err);
      return 3;
    } catch (RuntimeException e) {
      err.println(errorLine(jfr, e));
      if (args.verbose()) e.printStackTrace(err);
      return 4;
    }

    // The report is on disk and its line is printed: nothing from here on may change the code.
    if (parsed.reusedScopeIds() > 0)
      err.println(reusedScopeIdsWarning(jfr, parsed.reusedScopeIds()));
    try {
      postReport.lines(jfr, parsed.model(), parsed.scopeTracerEvents()).forEach(err::println);
    } catch (Exception e) {
      err.println(
          WARNING
              + "could not check "
              + CliText.escape(jfr.toString())
              + " for problems: "
              + CliText.reason(e));
    }
    if (report != null && report.condensed()) {
      int scopes = parsed.model().scopes().size();
      err.println(condensedLine(jfr, scopes, args.maxScopesOrDefault(), report));
    }
    // Nothing here may change the code either: a bug in the summary is one more warning.
    try {
      var slow = slowCancelLine(jfr, parsed.model(), args.slowCancelOrDefault());
      if (slow != null) err.println(slow);
    } catch (RuntimeException e) {
      err.println(
          WARNING
              + "could not check "
              + CliText.escape(jfr.toString())
              + " for slow cancellations: "
              + CliText.reason(e));
    }
    return 0;
  }

  /**
   * The warning for a report that was condensed (#117): the recording's scope count, the limit, how
   * many of the runs the report holds, and the option that gives all of them.
   */
  static String condensedLine(Path jfr, int scopes, int limit, HtmlRenderer.Report report) {
    return WARNING
        + CliText.escape(jfr.toString())
        + " has "
        + count(scopes, "scope")
        + ", more than the limit of "
        + limit
        + ": the report is condensed, it holds "
        + report.heldRuns()
        + " of its "
        + report.runs()
        + " runs. Run again with --max-scopes=unlimited for every run, or --format=json for the"
        + " data";
  }

  /**
   * The summary line for the tasks that kept running more than {@code threshold} after their scope
   * was cancelled (#251), or {@code null} when there are none: how many, in how many scopes, and
   * the slowest, by scope name, task id and name, and its text from the report ({@code still
   * running at least +X after cancel} for a task with no completion in a scope with no close, a
   * lower bound). Computed from the model like every warning, so the agent's recordings and {@code
   * TracedScope}'s give the same line.
   */
  static String slowCancelLine(Path jfr, TraceModel model, Duration threshold) {
    var slow = SlowCancel.slowTasks(model, threshold);
    if (slow.isEmpty()) return null;
    var worst = slow.get(0);
    for (var candidate : slow) {
      if (candidate.note().after().compareTo(worst.note().after()) > 0) worst = candidate;
    }
    long scopes = slow.stream().map(t -> t.scope().scopeId()).distinct().count();
    String name = worst.task().taskName();
    return WARNING
        + CliText.escape(jfr.toString())
        + " has "
        + count(slow.size(), "task")
        + " in "
        + count(scopes, "scope")
        + " that kept running more than "
        + ReportFormat.formatDuration(threshold)
        + " after their scope was cancelled; the slowest is task #"
        + worst.task().taskId()
        + (name == null || name.isBlank() ? "" : " \"" + CliText.escape(name, 100) + "\"")
        + " of scope \""
        + CliText.escape(worst.scope().name(), 100)
        + "\", "
        + worst.note().text();
  }

  /**
   * The one error line for {@code e}, caught while reading {@code jfr} or writing the report:
   * {@code file not found} with the escaped path ({@code <unknown>} when the exception has none)
   * for a {@link NoSuchFileException}, {@code I/O error} for another {@link IOException}, and
   * {@code failed to parse JFR recording} for anything else. Messages go through {@link
   * CliText#detail(Throwable)}, so the line is one line with no raw control characters.
   */
  static String errorLine(Path jfr, Exception e) {
    if (e instanceof NoSuchFileException missing) {
      String file = missing.getFile();
      return "analyzer: file not found: " + (file == null ? "<unknown>" : CliText.escape(file));
    }
    if (e instanceof IOException) {
      return "analyzer: I/O error: " + CliText.detail(e);
    }
    return "analyzer: failed to parse JFR recording "
        + CliText.escape(jfr.toString())
        + ": "
        + CliText.detail(e);
  }

  /**
   * The {@code analyzer: warning:} lines for {@code model}, read from {@code jfr}. A model with no
   * scopes gives one line: for a recording with no scope-tracer events, or for one whose
   * scope-tracer events all lack their {@code ScopeOpened}. A model with scopes gives none for a
   * complete recording and up to two otherwise, from {@link TraceModel#missingEvents()}: first the
   * events missing from the recording, then the scopes and tasks that had not finished when it was
   * written, the same two things the report's recording notice keeps apart (#245). {@code
   * eventsWhenEmpty} is the number of scope-tracer events in the file, counted by the read that
   * built the model and used only when the model has no scopes. Computed from the model, not from
   * log output, so a recording made by the agent and one made with {@code TracedScope} get the same
   * lines.
   */
  static List<String> warnings(Path jfr, TraceModel model, long eventsWhenEmpty) {
    String input = CliText.escape(jfr.toString());
    if (model.scopes().isEmpty() && eventsWhenEmpty == 0) {
      return List.of(
          WARNING
              + input
              + " contains no scope-tracer events: the program was not run with the"
              + " scope-tracer agent or TracedScope, or the recording did not enable"
              + " com.ionutbanu.scopetracer.* events");
    }
    if (model.scopes().isEmpty()) {
      return List.of(
          WARNING
              + input
              + " holds "
              + count(eventsWhenEmpty, "scope-tracer event")
              + " but no ScopeOpened event, so the report shows no scopes. Their scopes were"
              + " opened before the recording started, or JFR dropped the events; see "
              + BUFFER_TUNING_URL);
    }
    var missing = model.missingEvents();
    var lines = new ArrayList<String>();
    if (missing.anyMissing()) lines.add(missingLine(input, missing));
    if (missing.anyUnfinished()) lines.add(unfinishedLine(input, missing));
    return List.copyOf(lines);
  }

  /** The events missing from the recording, one item per non-zero count. */
  private static String missingLine(String input, MissingEvents missing) {
    var items = new ArrayList<String>();
    long tasks = missing.tasksWithoutCompletionInClosedScopes();
    if (tasks > 0) {
      items.add(
          count(tasks, "task")
              + " without a completion event in a closed scope, drawn as incomplete");
    }
    long completions = missing.completionsWithoutFork();
    if (completions > 0) {
      items.add(
          count(completions, "completion event")
              + " without a TaskForked event, left out of the report");
    }
    long scopes = missing.scopesWithoutOpen();
    if (scopes > 0) {
      items.add(
          count(scopes, "scope")
              + " without a ScopeOpened event, holding "
              + count(missing.eventsWithoutOpen(), "event")
              + ", left out of the report (a scope opened before the recording started has none"
              + " either)");
    }
    return WARNING
        + input
        + " is missing events: "
        + String.join("; ", items)
        + ". JFR drops events when a thread's buffer fills (see "
        + BUFFER_TUNING_URL
        + ")";
  }

  /** The scopes and tasks that had not finished when the recording was written. */
  private static String unfinishedLine(String input, MissingEvents missing) {
    var counts = new ArrayList<String>();
    long scopes = missing.scopesWithoutClose();
    long tasks = missing.tasksWithoutCompletionInOpenScopes();
    if (scopes > 0) counts.add(count(scopes, "scope") + " without a close event");
    if (tasks > 0) counts.add(count(tasks, "task") + " without a completion event");
    return WARNING
        + input
        + " has "
        + String.join(" and ", counts)
        + "; the report draws them as incomplete. Either they were still running when the"
        + " recording was written, or JFR dropped their events (see "
        + BUFFER_TUNING_URL
        + ")";
  }

  /**
   * The warning for a recording in which {@code reused} scope ids are opened more than once: the
   * recordings of several JVMs were probably concatenated, each JVM numbering its scopes from 1,
   * and the model holds one scope per id.
   */
  static String reusedScopeIdsWarning(Path jfr, long reused) {
    return WARNING
        + CliText.escape(jfr.toString())
        + " opens "
        + count(reused, "scope id")
        + " more than once: it looks like the recordings of several JVMs were concatenated, and"
        + " each JVM numbers its scopes from 1. Their scopes overwrite each other, so the report"
        + " shows fewer scopes and tasks than ran. Analyze each JVM's recording on its own";
  }

  private static String count(long n, String noun) {
    return n + " " + noun + (n == 1 ? "" : "s");
  }

  /**
   * Reads {@code args}. Options may be anywhere, each at most once. {@code -h} or {@code --help} is
   * help only as the only argument.
   */
  static Arguments parse(String[] args) {
    if (args.length == 1 && (args[0].equals("-h") || args[0].equals("--help"))) {
      return new Arguments.Help();
    }
    boolean json = false;
    boolean verbose = false;
    Duration slowCancel = null;
    Integer maxScopes = null;
    var positional = new ArrayList<String>();
    for (String arg : args) {
      if (arg.length() > 1 && arg.startsWith("-")) {
        switch (arg) {
          case "--format=json" -> {
            if (json) return new Arguments.Wrong();
            json = true;
          }
          case "--verbose" -> {
            if (verbose) return new Arguments.Wrong();
            verbose = true;
          }
          default -> {
            if (arg.startsWith(MAX_SCOPES_OPTION)) {
              if (maxScopes != null) return new Arguments.Wrong();
              maxScopes = parseMaxScopes(arg.substring(MAX_SCOPES_OPTION.length()));
              if (maxScopes == null) return new Arguments.Wrong();
              break;
            }
            if (!arg.startsWith(SLOW_CANCEL_OPTION) || slowCancel != null) {
              return new Arguments.Wrong();
            }
            slowCancel = SlowCancel.parseDuration(arg.substring(SLOW_CANCEL_OPTION.length()));
            if (slowCancel == null) return new Arguments.Wrong();
          }
        }
      } else {
        positional.add(arg);
      }
    }
    if (positional.size() != 2) return new Arguments.Wrong();
    return new Arguments.Analyze(
        positional.get(0), positional.get(1), json, verbose, slowCancel, maxScopes);
  }

  /**
   * The value of {@code --max-scopes}: {@code unlimited} is {@link HtmlRenderer#UNLIMITED}, ASCII
   * digits are a whole number of at least 1 that fits an {@code int}; anything else, {@code null}.
   */
  static Integer parseMaxScopes(String text) {
    if (text.equals("unlimited")) return HtmlRenderer.UNLIMITED;
    if (text.isEmpty()
        || text.length() > 10
        || text.charAt(0) == '0'
        || !text.chars().allMatch(c -> c >= '0' && c <= '9')) {
      return null;
    }
    long n = Long.parseLong(text);
    return n >= 1 && n <= Integer.MAX_VALUE ? (int) n : null;
  }

  /** What a command line asks for. */
  sealed interface Arguments {

    /** {@code -h} or {@code --help} alone: the usage on stdout, exit 0. */
    record Help() implements Arguments {}

    /** Not a valid command line: the usage on stderr, exit 1. */
    record Wrong() implements Arguments {}

    /**
     * Analyze {@code input} into {@code output}. {@code slowCancel} is the {@code --slow-cancel}
     * threshold and {@code maxScopes} the {@code --max-scopes} limit, each {@code null} when not
     * given.
     */
    record Analyze(
        String input,
        String output,
        boolean json,
        boolean verbose,
        Duration slowCancel,
        Integer maxScopes)
        implements Arguments {

      /** {@code maxScopes}, or {@link HtmlRenderer#DEFAULT_MAX_SCOPES}. */
      int maxScopesOrDefault() {
        return maxScopes != null ? maxScopes : HtmlRenderer.DEFAULT_MAX_SCOPES;
      }

      /** {@code slowCancel}, or the default of 100 ms. */
      Duration slowCancelOrDefault() {
        return slowCancel != null ? slowCancel : SlowCancel.DEFAULT_THRESHOLD;
      }
    }
  }
}
