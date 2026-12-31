package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.RunFacts.ScopeTask;
import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The words for one run: a headline, a lede and one sentence for each step of {@link RunStory}.
 * Every sentence follows from a step, a {@link RunVerdict}, {@link RunFacts} or {@link
 * SlowCancel#note}: nothing is attributed here, so the limits are theirs.
 *
 * <p>{@link #headline}, {@link #lede} and {@link #step} return escaped HTML, with task labels in
 * {@code <b class="task">} and scope names in {@code <b class="scope">}.
 */
final class RunWords {

  /** The colour of a step. */
  enum Tone {
    OPEN,
    FAIL,
    CANCEL,
    IGNORED,
    OK
  }

  private static final String JOINER_PREFIX = "Joiner.";
  private static final Pattern CALLER_NAME = Pattern.compile("[^#\\s]+#([^#\\s:]+:\\d+)");
  private static final Pattern LINE_BREAKS = Pattern.compile("\\R+");
  private static final int MAX_MESSAGE = 200;
  private static final int MAX_NAMES = 5;

  private final Run run;
  private final List<RunStory.Step> steps;
  private final SlowCancel.Context context;

  private final Map<Long, ScopeRecord> scopes = new HashMap<>();

  /** Scope names as shown, unescaped. */
  private final Map<Long, String> scopeNames = new HashMap<>();

  private final Map<Long, Boolean> answered = new HashMap<>();

  /** Task labels by scope id then task id, filled when a scope is first asked for. */
  private final Map<Long, Map<Long, String>> labels = new HashMap<>();

  RunWords(Run run, List<RunStory.Step> steps, SlowCancel.Context context) {
    this.run = run;
    this.steps = steps;
    this.context = context;
    var total = new HashMap<String, Integer>();
    for (var scope : run.scopes()) total.merge(baseName(scope), 1, Integer::sum);
    var seen = new HashMap<String, Integer>();
    for (var scope : run.scopes()) {
      scopes.put(scope.scopeId(), scope);
      String name = baseName(scope);
      scopeNames.put(
          scope.scopeId(),
          total.get(name) == 1 ? name : name + " (" + seen.merge(name, 1, Integer::sum) + ")");
    }
  }

  static Tone tone(RunStory.Step s) {
    return switch (s.kind()) {
      case OPENED, OPENED_NESTED, CLOSED -> Tone.OPEN;
      case FAILED, RETHROWN -> Tone.FAIL;
      case CANCELLED -> Tone.CANCEL;
      case IGNORED_CANCEL -> Tone.IGNORED;
      case SET_TIME -> Tone.OK;
    };
  }

  static String verdict(RunVerdict v) {
    return switch (v) {
      case SUCCEEDED -> "succeeded";
      case FAILED -> "failed";
      case FAILED_WITHOUT_THROWING -> "failure ignored";
      case FAILED_THROW_UNKNOWN -> "task failed";
      case TIMED_OUT -> "timed out";
      case CANCELLED -> "cancelled";
      case CANCELLED_CAUSE_UNKNOWN -> "tasks cancelled";
      case UNFINISHED -> "unfinished";
    };
  }

  /**
   * The label of {@code task} of {@code scope}, unescaped: {@code method:line} for a name of the
   * shape {@code Class#method:line}, any other name whole, {@code task #N} without one, and {@code
   * #N} after a label that another task of the scope shares.
   */
  String label(ScopeRecord scope, TaskRecord task) {
    return labels
        .computeIfAbsent(scope.scopeId(), id -> labelsOf(scope))
        .getOrDefault(task.taskId(), shortName(task));
  }

  private static Map<Long, String> labelsOf(ScopeRecord scope) {
    var total = new HashMap<String, Integer>();
    for (var task : scope.tasks()) total.merge(shortName(task), 1, Integer::sum);
    var result = new HashMap<Long, String>();
    for (var task : scope.tasks()) {
      String name = shortName(task);
      result.put(task.taskId(), total.get(name) == 1 ? name : name + " #" + task.taskId());
    }
    return result;
  }

  /** {@link #label} without the {@code #N} that tells apart tasks sharing one, unescaped. */
  static String shortName(TaskRecord task) {
    String name = task.taskName();
    return name == null || name.isBlank() ? "task #" + task.taskId() : shortened(name);
  }

  /**
   * {@code method:line} for a name of the shape {@code Class#method:line}, any other name whole.
   */
  static String shortened(String name) {
    var caller = CALLER_NAME.matcher(name);
    return caller.matches() ? caller.group(1) : name;
  }

  /** The name of {@code scope}, a scope of this run, as the sentences show it, unescaped. */
  String scopeName(ScopeRecord scope) {
    return scopeNames.get(scope.scopeId());
  }

  /** A recorded joiner as the sentences show it, unescaped. */
  static String joinerName(String joiner) {
    return joiner.startsWith(JOINER_PREFIX) ? joiner.replace(JOINER_PREFIX, "") : joiner;
  }

  private static String baseName(ScopeRecord scope) {
    String name = scope.name();
    return name == null || name.isBlank() ? "scope #" + scope.scopeId() : name;
  }

  // ── headline and lede ──────────────────────────────────────────────────────

  String headline() {
    var root = run.root();
    String r = scope(root);
    return switch (RunVerdict.of(run, root)) {
      case SUCCEEDED -> r + " succeeded in " + formatDuration(run.duration().orElseThrow());
      case FAILED -> failedHeadline();
      case FAILED_WITHOUT_THROWING -> finishedHeadline();
      case FAILED_THROW_UNKNOWN ->
          RunFacts.rootCause(run)
              .map(cause -> task(cause) + " failed in " + r)
              .orElse("A task failed in " + r);
      case TIMED_OUT -> r + " reached " + deadline(root);
      case CANCELLED -> r + " was cancelled";
      case CANCELLED_CAUSE_UNKNOWN -> "Tasks of " + r + " were cancelled";
      case UNFINISHED ->
          root.closeTime() == null
              ? "The recording does not show " + r + " finishing"
              : r
                  + " closed, but the recording is missing the end of "
                  + tasks(
                      (int)
                          root.tasks().stream()
                              .filter(t -> t.completionTime() == null && !root.neverStarted(t))
                              .count());
    };
  }

  private String failedHeadline() {
    var root = run.root();
    String r = scope(root);
    var cause = RunFacts.rootCause(run);
    if (cause.isPresent()) {
      return r + " failed because " + task(cause.get()) + " threw " + thrown(cause.get().task());
    }
    if (JoinThrow.threwItself(root)) return r + " failed because join() " + joinThrew(root);
    return threwItselfBelow()
        .map(
            s ->
                r
                    + " failed because "
                    + (JoinThrow.threwItself(s) ? "join() of " : "")
                    + scope(s)
                    + ", a scope inside it, "
                    + howItThrew(s))
        .orElse(r + " failed");
  }

  /** What a scope that threw with no task to blame did, after its name. */
  private static String howItThrew(ScopeRecord scope) {
    if (JoinThrow.threwItself(scope)) return joinThrew(scope);
    return JoinThrow.threwEmpty(scope) ? "forked no tasks" : "reached " + deadline(scope);
  }

  /** {@code threw E}, the class {@code join()} threw, or {@code threw} where it is not recorded. */
  private static String joinThrew(ScopeRecord scope) {
    String type = scope.join().exceptionType();
    return type == null ? "threw" : "threw " + simpleName(type);
  }

  private static boolean hasFailedTask(ScopeRecord scope) {
    return scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Failed);
  }

  /**
   * The scope that the walk of {@link RunFacts#rootCause} stops at because it threw with no task to
   * blame: at its deadline, with no tasks forked, or with no failed task.
   */
  private Optional<ScopeRecord> threwItselfBelow() {
    var scope = run.root();
    var failure = RunFacts.earliestBlamable(scope);
    while (failure.isPresent()) {
      var next = RunFacts.explaining(run, new ScopeTask(scope, failure.get()));
      if (next.isEmpty()) break;
      scope = next.get();
      if (JoinThrow.deadlinePassed(scope)
          || JoinThrow.threwEmpty(scope)
          || JoinThrow.threwItself(scope)) {
        return Optional.of(scope);
      }
      if (JoinThrow.of(run, scope) == JoinThrow.UNKNOWN) break;
      failure = RunFacts.rethrownFailure(scope);
    }
    return Optional.empty();
  }

  private String finishedHeadline() {
    var root = run.root();
    String r = scope(root);
    int failures = countedFailures(root);
    var cause = RunFacts.rootCause(run);
    if (cause.isPresent() && failures == 1) {
      return r
          + " finished, but "
          + task(cause.get())
          + " failed and "
          + r
          + "'s join() did not"
          + " throw";
    }
    return r
        + " finished, but "
        + (failures == 1 ? "a task" : tasks(failures))
        + " failed and its join() did not throw";
  }

  private static int countedFailures(ScopeRecord scope) {
    return (int) scope.tasks().stream().filter(t -> JoinThrow.counts(scope, t)).count();
  }

  String lede() {
    var verdict = RunVerdict.of(run, run.root());
    var sentences = new ArrayList<String>();
    verdictLede(verdict, sentences);
    cancelledTasks(sentences);
    if (verdict == RunVerdict.SUCCEEDED) nestedFailures(sentences);
    stuck(sentences);
    return String.join(" ", sentences);
  }

  private void verdictLede(RunVerdict verdict, List<String> out) {
    var root = run.root();
    String r = scope(root);
    switch (verdict) {
      case SUCCEEDED -> succeededLede(out);
      case FAILED ->
          RunFacts.rootCause(run)
              .ifPresentOrElse(
                  cause -> startedIn(cause, out),
                  () -> {
                    if (JoinThrow.threwEmpty(root)) {
                      out.add("It forked no tasks, so join() had no result to return and threw.");
                    } else if (JoinThrow.threwItself(root)) {
                      out.add(
                          (hasFailedTask(root) ? "join()" : "No task of " + r + " failed; join()")
                              + " itself "
                              + joinThrew(root)
                              + ".");
                    } else if (threwItselfBelow().isEmpty()) {
                      out.add("The recording does not say which failure caused it.");
                    }
                  });
      case FAILED_WITHOUT_THROWING -> {
        boolean one = countedFailures(root) == 1;
        if (one) RunFacts.rootCause(run).ifPresent(cause -> startedIn(cause, out));
        out.add(
            one
                ? "The failure shows only where the code checks the subtask."
                : "The failures show only where the code checks the subtasks.");
      }
      case FAILED_THROW_UNKNOWN -> {
        RunFacts.rootCause(run).ifPresent(cause -> startedIn(cause, out));
        out.add("The recording does not say whether join() threw.");
      }
      case TIMED_OUT -> {
        if (!ScopeCancelledEvent.CAUSE_TIMEOUT.equals(root.cancelCause())) {
          out.add(
              "join() found that the deadline had passed. The recording does not say when that"
                  + " was.");
          return;
        }
        var running =
            root.tasks().stream()
                .filter(t -> SlowCancel.note(root, t, context) != null)
                .map(t -> task(root, t))
                .toList();
        if (!running.isEmpty()) out.add("Still running at that point: " + commas(running) + ".");
      }
      case CANCELLED ->
          out.add(
              ScopeCancelledEvent.CAUSE_CLOSE.equals(root.cancelCause())
                      || root.join() != null && root.join().notCalled()
                  ? "It was closed before join()."
                  : "Its owner was interrupted.");
      case CANCELLED_CAUSE_UNKNOWN -> {
        if (root.cancelTime() == null) {
          out.add(
              "The recording does not say why: it holds no cancel event for "
                  + r
                  + ". A deadline on a TracedScope, or a recording made before 0.7.0, looks like"
                  + " this.");
        } else if (root.cancelCause().isBlank()) {
          out.add("The recording does not say why.");
        } else {
          out.add(
              "The recording does not say why: it gives a cause this version does not know ("
                  + escape(root.cancelCause())
                  + ").");
        }
      }
      case UNFINISHED -> {
        if (root.closeTime() == null) {
          out.add(
              "It was still running when the recording was written, or its close event was"
                  + " dropped.");
        }
      }
    }
  }

  private void startedIn(ScopeTask cause, List<String> out) {
    if (cause.scope().scopeId() != run.root().scopeId()) {
      out.add("It started in the nested scope " + scope(cause.scope()) + ".");
    }
  }

  private void succeededLede(List<String> out) {
    var root = run.root();
    var named =
        steps.stream()
            .filter(s -> s.kind() == RunStory.StepKind.CANCELLED && s.scopeId() == root.scopeId())
            .findFirst()
            .flatMap(s -> run.task(root, s.causeTaskId()));
    var winner = named.filter(t -> t.outcome() instanceof TaskOutcome.Success);
    int count = root.tasks().size();
    if (answered(root)) {
      var successes =
          root.tasks().stream().filter(t -> t.outcome() instanceof TaskOutcome.Success).toList();
      if (count > 1 && winner.isPresent() && firstSuccess(root, winner.get())) {
        out.add(
            task(root, winner.get())
                + " answered first, so the other "
                + (count == 2 ? "task" : tasks(count - 1))
                + wasOrWere(count - 1)
                + " not needed.");
      } else if (count > 1 && successes.size() == 1) {
        out.add(
            task(root, successes.get(0))
                + " answered, so the other "
                + (count == 2 ? "task" : tasks(count - 1))
                + wasOrWere(count - 1)
                + " not needed.");
      } else if (count == 1) {
        out.add(task(root, successes.get(0)) + " answered.");
      } else {
        out.add("It needed one answer and got it.");
      }
      return;
    }
    long critical = HtmlRenderer.criticalTaskId(root);
    if (critical != -1) {
      String t = task(root, run.task(root, critical).orElseThrow());
      out.add(
          count == 1
              ? "Its one task, " + t + ", returned."
              : (count == 2 ? "Both tasks" : "All " + tasks(count))
                  + " returned. "
                  + t
                  + " finished last, so join() could not return before it.");
    } else if (winner.isPresent()) {
      out.add(
          "Its joiner cancelled "
              + scope(root)
              + " after "
              + task(root, winner.get())
              + " returned.");
    } else {
      named
          .filter(root::neverStarted)
          .ifPresent(
              t ->
                  out.add(
                      "Its joiner cancelled "
                          + scope(root)
                          + " while "
                          + task(root, t)
                          + " was being forked."));
    }
  }

  /** Whether no other success of {@code scope} completed earlier than {@code winner}. */
  private static boolean firstSuccess(ScopeRecord scope, TaskRecord winner) {
    return scope.tasks().stream()
        .noneMatch(
            t ->
                t.outcome() instanceof TaskOutcome.Success
                    && t.completionTime() != null
                    && winner.completionTime() != null
                    && t.completionTime().isBefore(winner.completionTime()));
  }

  /** {@link RunVerdict#answered}, which reads every task of {@code scope}, asked once. */
  private boolean answered(ScopeRecord scope) {
    return answered.computeIfAbsent(scope.scopeId(), id -> RunVerdict.answered(scope));
  }

  /**
   * The scopes under a task, of an answered scope, that did not succeed: discarded on purpose, as
   * are the other tasks of an answered scope.
   */
  private Set<Long> discardedScopes() {
    var discarded = new HashSet<Long>();
    // run.scopes() has every scope after its parent
    for (var scope : run.scopes()) {
      var parent = run.parentScope(scope);
      if (parent.isEmpty()) continue;
      if (discarded.contains(parent.get().scopeId())
          || answered(parent.get())
              && run.parentTask(scope)
                  .filter(t -> !(t.outcome() instanceof TaskOutcome.Success))
                  .isPresent()) {
        discarded.add(scope.scopeId());
      }
    }
    return discarded;
  }

  private void cancelledTasks(List<String> out) {
    if (answered(run.root())) return;
    var discarded = discardedScopes();
    int count = 0;
    for (var scope : run.scopes()) {
      if (discarded.contains(scope.scopeId()) || answered(scope)) continue;
      count +=
          (int)
              scope.tasks().stream()
                  .filter(t -> t.outcome() instanceof TaskOutcome.Cancelled)
                  .count();
    }
    if (count > 0) out.add(tasks(count) + wasOrWere(count) + " cancelled.");
  }

  private void nestedFailures(List<String> out) {
    var discarded = discardedScopes();
    var in = new HashSet<Long>();
    int count = 0;
    long one = -1;
    for (var s : steps) {
      if (s.kind() != RunStory.StepKind.FAILED
          || s.afterCancel()
          || s.scopeId() == run.root().scopeId()
          || discarded.contains(s.scopeId())
          || answered(scopes.get(s.scopeId()))) {
        continue;
      }
      count++;
      one = s.scopeId();
      in.add(one);
    }
    if (count == 0) return;
    String where = in.size() == 1 ? scope(scopes.get(one)) : in.size() + " nested scopes";
    out.add(tasks(count) + " failed on the way, in " + where + ", and the run went on.");
  }

  private void stuck(List<String> out) {
    ScopeTask longest = null;
    SlowCancel.Note note = null;
    int count = 0;
    for (var s : steps) {
      if (s.kind() != RunStory.StepKind.IGNORED_CANCEL) continue;
      var scope = scopes.get(s.scopeId());
      var task = run.task(scope, s.taskId()).orElseThrow();
      var next = SlowCancel.note(scope, task, context);
      count++;
      if (note == null || next.after().compareTo(note.after()) > 0) {
        note = next;
        longest = new ScopeTask(scope, task);
      }
    }
    if (longest == null) return;
    out.add(
        task(longest)
            + " kept running "
            + (note.stillRunning() ? "for at least " : "")
            + formatDuration(note.after())
            + " after the cancel.");
    if (count > 1) out.add("So did " + (count - 1) + " other " + noun(count - 1) + ".");
  }

  // ── steps ──────────────────────────────────────────────────────────────────

  String step(RunStory.Step s) {
    var scope = scopes.get(s.scopeId());
    return switch (s.kind()) {
      case OPENED -> opened(scope);
      case OPENED_NESTED -> openedNested(s, scope);
      case FAILED -> failed(s, scope);
      case RETHROWN -> rethrown(s, scope);
      case CANCELLED -> cancelled(s, scope) + stillRunning(scope) + alreadyReturned(scope);
      case IGNORED_CANCEL -> ignoredCancel(s, scope);
      case SET_TIME -> setTime(s, scope);
      case CLOSED -> closed(scope);
    };
  }

  private String opened(ScopeRecord scope) {
    String thread = ReportFormat.displayThread(scope.ownerThreadName(), scope.ownerThreadId());
    var out = new StringBuilder(scope(scope));
    out.append(
        "<unknown>".equals(thread) ? " opens and" : " opens on thread " + escape(thread) + " and");
    out.append(" forks ").append(forks(scope)).append(". ");
    String joiner = scope.joiner();
    if (joiner == null) {
      out.append("The recording does not name its joiner.");
    } else {
      out.append("Its joiner is ").append(escape(joinerName(joiner))).append('.');
    }
    var timeout = scope.timeout();
    if (timeout != null) {
      out.append(" Its deadline is ")
          .append(timeout.isPositive() ? formatDuration(timeout) : "zero or less")
          .append('.');
    }
    return out.toString();
  }

  private String openedNested(RunStory.Step s, ScopeRecord scope) {
    var parent = scopes.get(s.causeScopeId());
    var opener = run.task(parent, s.causeTaskId());
    if (opener.isPresent()) {
      return task(parent, opener.get())
          + " opens "
          + scope(scope)
          + " and forks "
          + forks(scope)
          + " in it.";
    }
    return scope(scope)
        + " opens inside "
        + scope(parent)
        + "; the recording does not say which task opened it. It forks "
        + forks(scope)
        + ".";
  }

  private String failed(RunStory.Step s, ScopeRecord scope) {
    var task = run.task(scope, s.taskId()).orElseThrow();
    if (s.afterCancel()) {
      return task(scope, task)
          + " throws "
          + exceptionName(task)
          + " after "
          + scope(scope)
          + " was cancelled, so "
          + scope(scope)
          + " ignores it.";
    }
    return task(scope, task) + " throws " + thrown(task) + ".";
  }

  private String rethrown(RunStory.Step s, ScopeRecord parent) {
    var scope = scopes.get(s.causeScopeId());
    String t = task(parent, run.task(parent, s.taskId()).orElseThrow());
    String throwsIn = ", so join() inside " + t + " throws and " + t + " fails";
    String sentence;
    String too = " too";
    if (JoinThrow.deadlinePassed(scope)) {
      sentence = scope(scope) + " reached its deadline" + throwsIn;
      too = "";
    } else if (JoinThrow.threwEmpty(scope)) {
      sentence = scope(scope) + " forked no tasks" + throwsIn;
      too = "";
    } else if (JoinThrow.threwItself(scope)) {
      sentence =
          "join() of "
              + scope(scope)
              + " "
              + joinThrew(scope)
              + (hasFailedTask(scope) ? "" : " with no failed task")
              + throwsIn;
      too = "";
    } else if (JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner())) {
      sentence = "No task of " + scope(scope) + " succeeded" + throwsIn;
    } else {
      String c = run.task(scope, s.causeTaskId()).map(task -> task(scope, task)).orElse("A task");
      sentence = c + " failed in " + scope(scope) + throwsIn;
    }
    if (!s.afterCancel()) return sentence + too + ".";
    return sentence
        + " after "
        + scope(parent)
        + " was cancelled, so "
        + scope(parent)
        + " ignores it.";
  }

  private String cancelled(RunStory.Step s, ScopeRecord scope) {
    String name = scope(scope);
    String cause = scope.cancelCause();
    if (CancelCause.isJoiner(cause)) return cancelledByJoiner(s, scope);
    if (ScopeCancelledEvent.CAUSE_TIMEOUT.equals(cause)) {
      return name + " reaches " + deadline(scope) + " and is cancelled.";
    }
    if (ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED.equals(cause)) {
      var opener =
          run.parentTask(scope)
              .map(t -> task(run.parentScope(scope).orElseThrow(), t))
              .orElse(null);
      return opener == null
          ? "The owner of " + name + " was interrupted, so " + name + " is cancelled."
          : opener + ", which opened " + name + ", was interrupted, so " + name + " is cancelled.";
    }
    if (ScopeCancelledEvent.CAUSE_CLOSE.equals(cause)) {
      return name + " is closed before join(), which cancels it.";
    }
    return name + " is cancelled" + (cause.isBlank() ? "" : " (" + escape(cause) + ")") + ".";
  }

  private String cancelledByJoiner(RunStory.Step s, ScopeRecord scope) {
    String name = scope(scope);
    var named = run.task(scope, s.causeTaskId());
    if (named.isEmpty()) {
      return "The joiner of " + name + " cancels it. The recording does not say after which task.";
    }
    var task = named.get();
    String t = task(scope, task);
    return switch (task.outcome()) {
      case TaskOutcome.Failed f -> t + " failed, so the joiner of " + name + " cancels it.";
      case TaskOutcome.Success ok ->
          answered(scope) && firstSuccess(scope, task)
              ? t
                  + " is the first to succeed. "
                  + name
                  + " needs one answer, so its joiner cancels "
                  + name
                  + "."
              : "After " + t + " returns, the joiner of " + name + " cancels it.";
      case TaskOutcome.Cancelled c ->
          "After " + t + " ends, the joiner of " + name + " cancels it.";
      case null ->
          "The joiner of "
              + name
              + " cancels it while "
              + t
              + " is being forked, so "
              + t
              + " never starts.";
    };
  }

  /** Who was still running at the cancel of {@code scope}, with a leading space, or nothing. */
  private String stillRunning(ScopeRecord scope) {
    var entries = new ArrayList<String>();
    for (var task : scope.tasks()) {
      var note = SlowCancel.note(scope, task, context);
      if (note == null) continue;
      entries.add(
          task(scope, task)
              + ", for "
              + (note.stillRunning() ? "at least " : "")
              + formatDuration(note.after())
              + " more");
    }
    if (entries.isEmpty()) return "";
    int more = entries.size() - MAX_NAMES;
    String listed = String.join("; ", entries.subList(0, Math.min(entries.size(), MAX_NAMES)));
    return " Still running then: " + listed + (more > 0 ? "; and " + more + " more" : "") + ".";
  }

  /** In a failed scope, who had returned by the cancel, with a leading space, or nothing. */
  private String alreadyReturned(ScopeRecord scope) {
    if (RunVerdict.of(run, scope) != RunVerdict.FAILED) return "";
    var returned =
        scope.tasks().stream()
            .filter(
                t ->
                    t.outcome() instanceof TaskOutcome.Success
                        && t.completionTime() != null
                        && !RunFacts.afterCancel(scope, t))
            .map(t -> task(scope, t))
            .toList();
    if (returned.isEmpty()) return "";
    return " "
        + and(returned)
        + " had already returned; join() throws instead of returning "
        + (returned.size() == 1 ? "its result." : "their results.");
  }

  private String ignoredCancel(RunStory.Step s, ScopeRecord scope) {
    var task = run.task(scope, s.taskId()).orElseThrow();
    var note = SlowCancel.note(scope, task, context);
    String t = task(scope, task);
    String after = formatDuration(note.after());
    if (note.stillRunning()) {
      return t
          + " was still running at least "
          + after
          + " after "
          + scope(scope)
          + " was cancelled, when the recording ended.";
    }
    String then =
        switch (task.outcome()) {
          case TaskOutcome.Success ok -> "returned";
          case TaskOutcome.Cancelled c -> "stopped";
          case TaskOutcome.Failed f -> "threw";
        };
    return t
        + " kept running "
        + after
        + " after "
        + scope(scope)
        + " was cancelled, then "
        + then
        + ".";
  }

  private String setTime(RunStory.Step s, ScopeRecord scope) {
    var task = run.task(scope, s.taskId()).orElseThrow();
    String t = task(scope, task);
    String after =
        task.forkTime() == null
            ? ""
            : ", "
                + formatDuration(Duration.between(task.forkTime(), task.completionTime()))
                + " after its fork";
    if (HtmlRenderer.criticalTaskId(scope) == task.taskId()
        && !JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner())) {
      return t
          + " finishes last"
          + after
          + ". "
          + scope(scope)
          + "'s join() cannot return before that.";
    }
    return t + " returns" + after + ".";
  }

  private String closed(ScopeRecord root) {
    String sentence =
        scope(root) + " closes after " + formatDuration(run.duration().orElseThrow()) + ".";
    return switch (RunVerdict.of(run, root)) {
      case FAILED -> sentence + " join() threw.";
      case FAILED_WITHOUT_THROWING -> sentence + " join() did not throw.";
      case FAILED_THROW_UNKNOWN -> sentence + " The recording does not say whether join() threw.";
      case SUCCEEDED, TIMED_OUT, CANCELLED, CANCELLED_CAUSE_UNKNOWN, UNFINISHED -> sentence;
    };
  }

  // ── names, numbers and text ────────────────────────────────────────────────

  private String scope(ScopeRecord scope) {
    return "<b class=\"scope\">" + escape(scopeName(scope)) + "</b>";
  }

  private String task(ScopeTask t) {
    return task(t.scope(), t.task());
  }

  private String task(ScopeRecord scope, TaskRecord task) {
    String name = task.taskName();
    boolean shortened = name != null && !shortened(name).equals(name);
    return "<b class=\"task\""
        + (shortened ? " title=\"" + escape(name) + "\"" : "")
        + ">"
        + escape(label(scope, task))
        + "</b>";
  }

  /** {@code its D deadline}, or {@code its deadline} where no positive timeout is recorded. */
  private static String deadline(ScopeRecord scope) {
    var timeout = scope.timeout();
    return timeout == null || !timeout.isPositive()
        ? "its deadline"
        : "its " + formatDuration(timeout) + " deadline";
  }

  /** The class name of what {@code task} threw, after its last dot. */
  private static String exceptionName(TaskRecord task) {
    return exceptionName(
        task.outcome() instanceof TaskOutcome.Failed failed ? failed.exceptionType() : null);
  }

  private static String exceptionName(String type) {
    return type == null || type.isBlank() ? "an exception" : simpleName(type);
  }

  /** A binary class name after its last dot, escaped. */
  static String simpleName(String type) {
    return escape(type.substring(type.lastIndexOf('.') + 1));
  }

  private static String thrown(TaskRecord task) {
    return task.outcome() instanceof TaskOutcome.Failed failed
        ? thrown(failed.exceptionType(), failed.exceptionMessage())
        : exceptionName(task);
  }

  /**
   * What was thrown, escaped: the class name after its last dot, or {@code an exception}, then
   * {@code : "message"} when there is a message, on one line and cut at {@link #MAX_MESSAGE}.
   */
  static String thrown(String type, String message) {
    if (message == null || message.isBlank()) return exceptionName(type);
    message = LINE_BREAKS.matcher(message).replaceAll(" ");
    if (message.length() > MAX_MESSAGE) {
      // not between the two halves of a surrogate pair
      int end =
          Character.isHighSurrogate(message.charAt(MAX_MESSAGE - 1))
              ? MAX_MESSAGE - 1
              : MAX_MESSAGE;
      message = message.substring(0, end) + "…";
    }
    return exceptionName(type) + ": \"" + escape(message) + "\"";
  }

  private static String noun(int count) {
    return count == 1 ? "task" : "tasks";
  }

  private static String tasks(int count) {
    return count + " " + noun(count);
  }

  private static String wasOrWere(int count) {
    return count == 1 ? " was" : " were";
  }

  private static String forks(ScopeRecord scope) {
    int count = scope.tasks().size();
    return count == 0 ? "no tasks" : tasks(count);
  }

  /** {@code a, b, c, d, e and 2 more}. */
  private static String commas(List<String> names) {
    int more = names.size() - MAX_NAMES;
    return more > 0
        ? String.join(", ", names.subList(0, MAX_NAMES)) + " and " + more + " more"
        : String.join(", ", names);
  }

  /** {@code a, b and c}, or {@link #commas} past five. */
  static String and(List<String> names) {
    int size = names.size();
    if (size == 1 || size > MAX_NAMES) return commas(names);
    return String.join(", ", names.subList(0, size - 1)) + " and " + names.get(size - 1);
  }
}
