package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.JoinFact;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Parses a {@code .jfr} recording produced by {@code scope-tracer-core} into a {@link TraceModel}.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * TraceModel model = JfrParser.parse(Path.of("recording.jfr"));
 * }</pre>
 */
public final class JfrParser {

  private static final Logger log = LoggerFactory.getLogger(JfrParser.class);

  private static final String EVENT_PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_OPENED = "com.ionutbanu.scopetracer.ScopeOpened";
  private static final String TASK_FORKED = "com.ionutbanu.scopetracer.TaskForked";
  private static final String TASK_SUCCEEDED = "com.ionutbanu.scopetracer.TaskSucceeded";
  private static final String TASK_FAILED = "com.ionutbanu.scopetracer.TaskFailed";
  private static final String TASK_CANCELLED = "com.ionutbanu.scopetracer.TaskCancelled";
  private static final String SCOPE_CLOSED = "com.ionutbanu.scopetracer.ScopeClosed";
  private static final String SCOPE_CANCELLED = "com.ionutbanu.scopetracer.ScopeCancelled";
  private static final List<String> KNOWN_TYPES =
      List.of(
          SCOPE_OPENED,
          TASK_FORKED,
          TASK_SUCCEEDED,
          TASK_FAILED,
          TASK_CANCELLED,
          SCOPE_CLOSED,
          SCOPE_CANCELLED);

  private JfrParser() {}

  /**
   * Parses all {@code com.ionutbanu.scopetracer.*} events from the given recording and reconstructs
   * the scope/task lifecycle model, including parent-child relationships between nested scopes.
   *
   * <p>Scope B is a child of task T in scope A when B's {@code ScopeOpened} and T's completion
   * event share a JFR thread id, and B's lifetime lies inside T's: B opened at or after T's fork,
   * and closed at or before T's completion or not at all. A task with no completion or no {@code
   * TaskForked}, or in a scope with no {@code ScopeOpened}, is nobody's parent. Completions are
   * indexed by thread id once and each scope looks up its own, so nesting is found in time linear
   * in the number of scopes and tasks. In a recording the JDK produced at most one task qualifies;
   * when more than one does (a hand-made recording, or the agent and {@code TracedScope} in one
   * JVM), the parent is the one with the smallest {@code scopeId}, then the smallest {@code
   * taskId}.
   *
   * <p>Every event carries a {@code scopeId} long that uniquely identifies the scope instance
   * across the recording. All internal maps are keyed by {@code scopeId}, which means two
   * concurrently-open scopes that share the same name (common when no {@code withName()} is
   * configured on the agent) can never interfere with each other.
   *
   * <p>Nothing here depends on the position of an event in the file. JFR flushes per-thread buffers
   * independently, so the events of one scope, even those of one thread, reach the file in no fixed
   * order: a {@code TaskForked}, a completion or a {@code ScopeClosed} can precede the scope's
   * {@code ScopeOpened}. Every event is therefore recorded under its {@code scopeId} as it is read,
   * and the model is assembled once the whole file has been read. Events of a scope whose {@code
   * ScopeOpened} is absent cannot be placed and are left out, as is a completion without a {@code
   * TaskForked}; the model's {@link TraceModel#leftOut()} counts both, from the same read, and
   * {@link TraceModel#missingEvents()} reports them with the scopes and tasks that have no end
   * event.
   *
   * <p>Tasks whose completion event is absent (still running when the recording was written, or
   * dropped by JFR) are included with {@code null} {@code completionTime} and {@code outcome}. A
   * task's thread name and id are those of its completion event, never of its {@code TaskForked},
   * which is emitted on the scope owner's thread: a task with no completion has thread name {@code
   * null} and thread id {@code -1}. Scopes whose {@code ScopeClosed} event is absent get a {@code
   * null} {@code closeTime}. A scope's {@code cancelTime} is the earliest {@code ScopeCancelled} of
   * its {@code scopeId}, wherever it is in the file, and {@code null} when it has none; its {@code
   * cancelThreadId} is the Java thread id of that same event, {@code null} when the scope has none
   * or the event has no thread, and its {@code cancelCause} that event's {@code cause} ({@code
   * joiner} when it has no such field, #250). One WARN names their counts; a task the JDK never
   * started because its closed scope was cancelled ({@link ScopeRecord#neverStarted(TaskRecord)}:
   * forked after the cancel, or the fork whose own {@code onFork} caused it) is not among them. At
   * DEBUG, one line per parse names the file, the number of events read by type, the number of
   * scopes and tasks, and the time the parse took.
   *
   * @param jfrFile path to the {@code .jfr} file; must be readable.
   * @return the complete trace model; scopes sorted by open time, tasks sorted by fork time.
   * @throws IOException if the file cannot be read or parsed.
   */
  public static TraceModel parse(Path jfrFile) throws IOException {
    return parseCounting(jfrFile).model();
  }

  /**
   * A parsed recording and the number of events of the seven scope-tracer types read from it,
   * counted while the file was read for the model; and the number of distinct {@code scopeId}s with
   * more than one {@code ScopeOpened} ({@code scopeId} is a per-JVM counter, so recordings of two
   * JVMs concatenated into one file repeat it, and the later scope overwrites the earlier one in
   * the model).
   */
  record Parsed(TraceModel model, long scopeTracerEvents, long reusedScopeIds) {}

  /**
   * {@link #parse(Path)}, also returning the number of events of the seven scope-tracer types,
   * taken from the same read. An event of another {@code com.ionutbanu.scopetracer.*} type is not
   * counted. For the CLI, to tell a recording with no scope-tracer events from one whose events
   * have no {@code ScopeOpened} to belong to, without opening the file again.
   */
  static Parsed parseCounting(Path jfrFile) throws IOException {
    // All maps are keyed by the scopeId long stamped on every JFR event. This uniquely identifies
    // each scope instance, eliminating any name-based collision between concurrent scopes.
    //
    // Events are stored as they are read, whatever their position in the file; only the scopes in
    // scopeOpens end up in the model.
    // scopeOpens is a LinkedHashMap, so iteration is in file order; the scopes are sorted by open
    // time below.
    var scopeOpens = new LinkedHashMap<Long, Instant>();
    var scopeNames = new HashMap<Long, String>();
    var scopeOwners = new HashMap<Long, String>();
    var scopeOwnerThreadIds = new HashMap<Long, Long>();
    var scopeJoiners = new HashMap<Long, String>();
    var scopeTimeouts = new HashMap<Long, Duration>();
    // The task a ScopeOpened names as its opener (#241): {parentScopeId, parentTaskId}.
    var scopeOpeners = new HashMap<Long, long[]>();
    var scopeCloses = new HashMap<Long, Instant>();
    var scopeJoins = new HashMap<Long, JoinFact>();
    var scopeCancels = new HashMap<Long, CancelData>();
    var forks = new HashMap<Long, Map<Long, ForkData>>();
    var completions = new HashMap<Long, Map<Long, CompletionData>>();
    // Events of the seven types per scopeId, whatever their type: what a scope with no ScopeOpened
    // held, for MissingEvents.eventsWithoutOpen.
    var eventsByScope = new HashMap<Long, Long>();
    var reusedIds = new HashSet<Long>();

    long startNanos = System.nanoTime();
    var eventCounts = new HashMap<String, Long>();
    // The latest startTime of any event in the file, of any type: the recording's end (#251).
    Instant recordingEnd = null;

    try (var file = new RecordingFile(jfrFile)) {
      while (file.hasMoreEvents()) {
        var event = file.readEvent();
        var type = event.getEventType().getName();
        var eventStart = event.getStartTime();
        if (eventStart != null && (recordingEnd == null || eventStart.isAfter(recordingEnd))) {
          recordingEnd = eventStart;
        }
        // An event of any other type, a scope-tracer type from a newer version included, is
        // skipped before one field is read: its fields are not ours, and getLong on a field it
        // lacks throws (#147).
        if (!KNOWN_TYPES.contains(type)) continue;
        eventCounts.merge(type, 1L, Long::sum);

        long scopeId = event.getLong("scopeId");
        var scopeName = event.getString("scopeName");
        var taskId = event.getLong("taskId");
        var threadName = event.getString("threadName");
        var time = event.getStartTime();
        var thread = event.getThread();
        long javaThreadId = thread != null ? thread.getJavaThreadId() : -1L;
        eventsByScope.merge(scopeId, 1L, Long::sum);

        switch (type) {
          case SCOPE_OPENED -> {
            if (scopeOpens.containsKey(scopeId)) reusedIds.add(scopeId);
            scopeOpens.put(scopeId, time);
            scopeNames.put(scopeId, scopeName);
            scopeOwners.put(scopeId, threadName);
            scopeOwnerThreadIds.put(scopeId, javaThreadId);
            // joiner was added in #156; older recordings have no such field. hasField is required.
            String joiner = event.hasField("joiner") ? event.getString("joiner") : null;
            if (joiner != null && !joiner.isBlank()) scopeJoiners.put(scopeId, joiner);
            else scopeJoiners.remove(scopeId);
            // timeoutNanos was added in #66; older recordings have no such field. hasField is
            // required. 0 is none recorded, -1 a zero or negative timeout.
            scopeTimeouts.remove(scopeId);
            if (event.hasField("timeoutNanos")) {
              long nanos = event.getLong("timeoutNanos");
              if (nanos > 0L) scopeTimeouts.put(scopeId, Duration.ofNanos(nanos));
              else if (nanos == -1L) scopeTimeouts.put(scopeId, Duration.ZERO);
            }
            // parentScopeId/parentTaskId were added in #241; older recordings have neither.
            scopeOpeners.remove(scopeId);
            if (event.hasField("parentScopeId") && event.hasField("parentTaskId")) {
              long parentScopeId = event.getLong("parentScopeId");
              if (parentScopeId > 0L) {
                scopeOpeners.put(
                    scopeId, new long[] {parentScopeId, event.getLong("parentTaskId")});
              }
            }
          }
          case TASK_FORKED -> {
            // taskName was added later — older recordings won't have it. hasField is required.
            String taskName = event.hasField("taskName") ? event.getString("taskName") : null;
            CallSite callSite = readCallSite(event);
            forks
                .computeIfAbsent(scopeId, k -> new HashMap<>())
                .put(taskId, new ForkData(time, taskName, callSite));
          }
          case TASK_SUCCEEDED ->
              completions
                  .computeIfAbsent(scopeId, k -> new HashMap<>())
                  .put(
                      taskId,
                      new CompletionData(
                          time, new TaskOutcome.Success(), threadName, javaThreadId));
          case TASK_FAILED -> {
            var exType = event.getString("exceptionType");
            var exMessage = event.getString("exceptionMessage");
            var stackTrace =
                event.hasField("exceptionStackTrace")
                    ? event.getString("exceptionStackTrace")
                    : null;
            completions
                .computeIfAbsent(scopeId, k -> new HashMap<>())
                .put(
                    taskId,
                    new CompletionData(
                        time,
                        new TaskOutcome.Failed(exType, exMessage, stackTrace),
                        threadName,
                        javaThreadId));
          }
          case TASK_CANCELLED ->
              completions
                  .computeIfAbsent(scopeId, k -> new HashMap<>())
                  .put(
                      taskId,
                      new CompletionData(
                          time, new TaskOutcome.Cancelled(), threadName, javaThreadId));
          case SCOPE_CLOSED -> {
            scopeCloses.put(scopeId, time);
            scopeJoins.put(scopeId, readJoin(event));
          }
          // At most one per scope from either producer; the earliest wins if a file has more, and
          // its thread with it. A null thread is an unknown one.
          case SCOPE_CANCELLED ->
              scopeCancels.merge(
                  scopeId,
                  new CancelData(
                      time,
                      thread != null ? javaThreadId : null,
                      // cause was added in #250; an older event was the joiner's, the only cause
                      CancelCause.read(event.hasField("cause"), cancelCause(event))),
                  (a, b) -> a.cancelTime().isAfter(b.cancelTime()) ? b : a);
          default -> {
            // unreachable: only KNOWN_TYPES get this far
          }
        }
      }
    }

    var parentRefs =
        findParents(
            scopeOpens,
            scopeCloses,
            scopeOwnerThreadIds,
            forks,
            completions,
            scopeNames,
            scopeOpeners);

    var scopes = new ArrayList<ScopeRecord>();
    for (var entry : scopeOpens.entrySet()) {
      long scopeId = entry.getKey();
      var scopeForks = forks.getOrDefault(scopeId, Map.of());
      var scopeCompletions = completions.getOrDefault(scopeId, Map.of());

      var tasks = new ArrayList<TaskRecord>();
      for (var forkEntry : scopeForks.entrySet()) {
        var id = forkEntry.getKey();
        var fork = forkEntry.getValue();
        var completion = scopeCompletions.get(id);
        tasks.add(
            new TaskRecord(
                id,
                fork.taskName(),
                completion != null ? completion.threadName() : null,
                completion != null ? completion.executingThreadId() : -1L,
                fork.forkTime(),
                completion != null ? completion.completionTime() : null,
                completion != null ? completion.outcome() : null,
                fork.callSite()));
      }
      tasks.sort(Comparator.comparing(TaskRecord::forkTime));
      var cancel = scopeCancels.get(scopeId);

      scopes.add(
          new ScopeRecord(
              scopeId,
              scopeNames.get(scopeId),
              scopeOwners.get(scopeId),
              scopeOwnerThreadIds.getOrDefault(scopeId, -1L),
              entry.getValue(),
              scopeCloses.get(scopeId),
              List.copyOf(tasks),
              parentRefs.get(scopeId),
              cancel != null ? cancel.cancelTime() : null,
              cancel != null ? cancel.threadId() : null,
              scopeJoiners.get(scopeId),
              cancel != null ? cancel.cause() : null,
              scopeTimeouts.get(scopeId),
              scopeJoins.get(scopeId)));
    }
    scopes.sort(Comparator.comparing(ScopeRecord::openTime));

    var model =
        new TraceModel(
            List.copyOf(scopes),
            leftOut(scopeOpens.keySet(), forks, completions, eventsByScope),
            recordingEnd);
    long incompleteScopes = incompleteScopes(model);
    long incompleteTasks = incompleteTasks(model);
    if (incompleteScopes > 0 || incompleteTasks > 0) {
      log.warn(
          "recording {} contains {} scope(s) without a close event and {} task(s) without a"
              + " completion event: they were still running when the recording was written, or"
              + " JFR dropped their events",
          jfrFile,
          incompleteScopes,
          incompleteTasks);
    }
    if (log.isDebugEnabled()) {
      var byType = new StringJoiner(", ");
      for (var type : KNOWN_TYPES) {
        byType.add(
            type.substring(EVENT_PREFIX.length()) + "=" + eventCounts.getOrDefault(type, 0L));
      }
      log.debug(
          "parsed {} in {} ms: events {}; {} scope(s), {} task(s)",
          jfrFile,
          (System.nanoTime() - startNanos) / 1_000_000,
          byType,
          model.scopes().size(),
          model.scopes().stream().mapToLong(s -> s.tasks().size()).sum());
    }
    long known = 0;
    for (var type : KNOWN_TYPES) known += eventCounts.getOrDefault(type, 0L);
    if (!reusedIds.isEmpty()) {
      log.warn(
          "recording {} opens {} scopeId(s) more than once: recordings of several JVMs were"
              + " probably concatenated; their scopes overwrite each other",
          jfrFile,
          reusedIds.size());
    }
    return new Parsed(model, known, reusedIds.size());
  }

  /**
   * The number of scopes in {@code model} without a close event ({@code closeTime} is null): still
   * open when the recording was written, or their {@code ScopeClosed} was dropped. Counted by scope
   * instance, nested scopes included.
   */
  static long incompleteScopes(TraceModel model) {
    return model.scopes().stream().filter(s -> s.closeTime() == null).count();
  }

  /**
   * The number of tasks in {@code model} without a completion event ({@code completionTime} or
   * {@code outcome} is null). A failed or cancelled task has a completion and is not counted, nor
   * is a task the JDK never started because its closed scope was cancelled ({@link
   * ScopeRecord#neverStarted(TaskRecord)}, as {@link TraceModel#missingEvents()}).
   */
  static long incompleteTasks(TraceModel model) {
    long count = 0;
    for (var scope : model.scopes()) {
      for (var task : scope.tasks()) {
        if ((task.completionTime() == null || task.outcome() == null)
            && !scope.neverStarted(task)) {
          count++;
        }
      }
    }
    return count;
  }

  /**
   * Counts what the model cannot show, from the maps the read filled: completions in a scope with a
   * {@code ScopeOpened} whose {@code TaskForked} is absent, by {@code (scopeId, taskId)}; and the
   * scopes with events but no {@code ScopeOpened}, with the number of their events.
   */
  private static TraceModel.LeftOut leftOut(
      Set<Long> opened,
      Map<Long, Map<Long, ForkData>> forks,
      Map<Long, Map<Long, CompletionData>> completions,
      Map<Long, Long> eventsByScope) {
    long completionsWithoutFork = 0;
    for (var entry : completions.entrySet()) {
      if (!opened.contains(entry.getKey())) continue;
      var scopeForks = forks.getOrDefault(entry.getKey(), Map.of());
      for (var taskId : entry.getValue().keySet()) {
        if (!scopeForks.containsKey(taskId)) completionsWithoutFork++;
      }
    }
    long scopesWithoutOpen = 0;
    long eventsWithoutOpen = 0;
    for (var entry : eventsByScope.entrySet()) {
      if (opened.contains(entry.getKey())) continue;
      scopesWithoutOpen++;
      eventsWithoutOpen += entry.getValue();
    }
    return new TraceModel.LeftOut(completionsWithoutFork, scopesWithoutOpen, eventsWithoutOpen);
  }

  /**
   * Reads the {@code callSite*} fields from a {@code TASK_FORKED} event into a {@link CallSite}, or
   * {@code null} when no class name was derived at emission time or the recording predates these
   * fields. The class name is the JVM binary name, fully qualified and uncut, as both producers
   * stamp it; it is passed through as recorded. {@code TaskForked} is an existing event type, so
   * reading these fields needs no new case in the event switch.
   */
  private static CallSite readCallSite(jdk.jfr.consumer.RecordedEvent event) {
    if (!event.hasField("callSiteClassName")) return null;
    String className = event.getString("callSiteClassName");
    if (className == null) return null;
    String methodName =
        event.hasField("callSiteMethodName") ? event.getString("callSiteMethodName") : null;
    Integer line = null;
    if (event.hasField("callSiteLine")) {
      int rawLine = event.getInt("callSiteLine");
      if (rawLine > 0) line = rawLine;
    }
    return new CallSite(className, methodName, line);
  }

  /**
   * Puts the scopes and tasks read from the file into {@link ScopeNesting}'s plain values: every
   * scope with a {@code ScopeOpened}, and every task with a completion event, with its fork time
   * when its {@code TaskForked} was read.
   */
  private static Map<Long, ScopeRecord.ParentRef> findParents(
      Map<Long, Instant> scopeOpens,
      Map<Long, Instant> scopeCloses,
      Map<Long, Long> scopeOwnerThreadIds,
      Map<Long, Map<Long, ForkData>> forks,
      Map<Long, Map<Long, CompletionData>> completions,
      Map<Long, String> scopeNames,
      Map<Long, long[]> scopeOpeners) {
    var scopes = new ArrayList<ScopeNesting.Scope>(scopeOpens.size());
    for (var entry : scopeOpens.entrySet()) {
      long scopeId = entry.getKey();
      scopes.add(
          new ScopeNesting.Scope(
              scopeId,
              scopeNames.get(scopeId),
              scopeOwnerThreadIds.getOrDefault(scopeId, -1L),
              entry.getValue(),
              scopeCloses.get(scopeId)));
    }
    var tasks = new ArrayList<ScopeNesting.Task>();
    for (var scopeEntry : completions.entrySet()) {
      long scopeId = scopeEntry.getKey();
      var scopeForks = forks.getOrDefault(scopeId, Map.of());
      for (var entry : scopeEntry.getValue().entrySet()) {
        var fork = scopeForks.get(entry.getKey());
        var completion = entry.getValue();
        tasks.add(
            new ScopeNesting.Task(
                scopeId,
                entry.getKey(),
                fork != null ? fork.forkTime() : null,
                completion.completionTime(),
                completion.executingThreadId()));
      }
    }
    var parents = new HashMap<>(ScopeNesting.detect(scopes, tasks).parents());
    // A ScopeOpened that names the task that opened it wins over the thread-id rule: the task
    // need not have a completion event, nor even a fork event (#241). The named scope must be in
    // the model and not the scope itself, otherwise the thread-id result stands.
    for (var entry : scopeOpeners.entrySet()) {
      long scopeId = entry.getKey();
      long parentScopeId = entry.getValue()[0];
      if (parentScopeId == scopeId || !scopeOpens.containsKey(parentScopeId)) continue;
      if (!scopeOpens.containsKey(scopeId)) continue;
      // A malformed recording can name scopes as each other's openers; an edge that would close a
      // cycle leaves no root to draw from, so it is ignored and the thread-id result stands.
      if (closesCycle(parents, scopeId, parentScopeId)) continue;
      parents.put(
          scopeId,
          new ScopeRecord.ParentRef(
              parentScopeId, scopeNames.get(parentScopeId), entry.getValue()[1]));
    }
    return parents;
  }

  /** Whether making {@code parentId} the parent of {@code scopeId} would make a cycle. */
  private static boolean closesCycle(
      Map<Long, ScopeRecord.ParentRef> parents, long scopeId, long parentId) {
    var seen = new HashSet<Long>();
    Long current = parentId;
    while (current != null && seen.add(current)) {
      if (current == scopeId) return true;
      var ref = parents.get(current);
      current = ref == null ? null : ref.parentScopeId();
    }
    return false;
  }

  private record ForkData(Instant forkTime, String taskName, CallSite callSite) {}

  private record CancelData(Instant cancelTime, Long threadId, String cause) {}

  /**
   * What a {@code ScopeClosed} says {@code join()} did, or {@code null}. The fields were added in
   * #399; older recordings have none of them. {@code hasField} is required.
   */
  private static JoinFact readJoin(RecordedEvent event) {
    return JoinFact.read(
        event.hasField("joinOutcome") ? event.getString("joinOutcome") : null,
        event.hasField("joinExceptionType") ? event.getString("joinExceptionType") : null,
        event.hasField("joinTimedOut") && event.getBoolean("joinTimedOut"));
  }

  /** The event's {@code cause}, or {@code null} when it has no such field. */
  private static String cancelCause(RecordedEvent event) {
    return event.hasField("cause") ? event.getString("cause") : null;
  }

  private record CompletionData(
      Instant completionTime, TaskOutcome outcome, String threadName, long executingThreadId) {}
}
