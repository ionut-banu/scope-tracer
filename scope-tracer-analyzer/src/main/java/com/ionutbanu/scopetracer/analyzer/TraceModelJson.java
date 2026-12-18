package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;

/**
 * Serialises a {@link TraceModel} to a JSON string. Hand-rolled to avoid pulling in a JSON library;
 * the schema is small and stable enough that the cost is justified.
 *
 * <p>The output is consumed by the in-browser "Export JSON" button embedded in the HTML report (see
 * {@link HtmlRenderer}), and written by the CLI's {@code --format=json} option ({@link
 * AnalyzerMain}), which is what the IntelliJ plugin's {@code TraceModelJsonParser} reads. The
 * goldens under {@code src/test/resources/contract/} pin this output, and the plugin's {@code
 * :model} tests parse them (#94): a change here is a change to the plugin's input.
 *
 * <h2>Schema</h2>
 *
 * <pre>{@code
 * {
 *   "scopes": [
 *     {
 *       "scopeId": 1, "name": "...", "ownerThreadName": "...", "ownerThreadId": 42,
 *       "joiner": "Joiner.awaitAllSuccessfulOrThrow" | null,
 *       "openTime": "2026-01-01T00:00:00Z", "closeTime": "..." | null, "cancelTime": "..." | null,
 *       "cancelCause": "joiner" | "owner-interrupted" | "close" | "timeout" | "..." | null,
 *       "timeoutNanos": 5000000000 | 0 | null,
 *       "parent": { "parentScopeId": 0, "scopeName": "...", "taskId": 7 } | null,
 *       "tasks": [
 *         {
 *           "taskId": 1, "taskName": "...", "threadName": "..." | null, "threadId": 17,
 *           "forkTime": "...", "completionTime": "..." | null,
 *           "outcome": { "type": "success" }
 *                    | { "type": "cancelled" }
 *                    | { "type": "failed", "exceptionType": "...", "exceptionMessage": "..." | null,
 *                        "stackTrace": "..." | null }
 *                    | null,
 *           "callSite": { "className": "...", "methodName": "..." | null, "line": 42 | null } | null
 *         }
 *       ]
 *     }
 *   ],
 *   "missing": {
 *     "scopesWithoutClose": 1, "tasksWithoutCompletionInOpenScopes": 1,
 *     "tasksWithoutCompletionInClosedScopes": 0, "completionsWithoutFork": 0,
 *     "scopesWithoutOpen": 0, "eventsWithoutOpen": 0
 *   },
 *   "repeatedScopes": [
 *     {
 *       "key": "order › fetch", "instances": 5, "success": 4, "failed": 1, "cancelled": 0,
 *       "incomplete": 0,
 *       "durationNanos": { "n": 5, "p50": 1234567, "p95": 2345678, "p99": null, "max": 2345678 },
 *       "withCriticalPath": 4,
 *       "tasks": [
 *         {
 *           "label": "load", "runs": 5, "failed": 0, "cancelled": 0, "unfinished": 0,
 *           "durationNanos": { "n": 5, "p50": 1000, "p95": 2000, "p99": null, "max": 2000 },
 *           "critical": 3,
 *           "callSite": { "className": "...", "methodName": "..." | null, "line": 42 | null } | null
 *         }
 *       ]
 *     }
 *   ],
 *   "recordingEnd": "2026-01-01T00:00:09Z" | null
 * }
 * }</pre>
 *
 * <p>{@code recordingEnd} is {@link TraceModel#recordingEnd()} (#251): the latest start time of any
 * event in the recording, an ISO instant, always written, last, {@code null} when the recording
 * held no event. A reader measures a task with no completion in a cancelled scope with no {@code
 * closeTime} to it: the task was running at least until then. A JSON from an analyzer before #251
 * has no such key, which reads as {@code null}. No "slow" flag is written: the threshold is the
 * reader's.
 *
 * <p>{@code missing} is {@link TraceModel#missingEvents()}: always written, after {@code scopes},
 * six numbers in the order above, every one {@code 0} for a recording with nothing missing. Counts
 * only, no sentences: a reader words them itself. The first two say what had not finished when the
 * recording was written; the other four what is missing from it ({@link MissingEvents}).
 *
 * <p>{@code repeatedScopes} is {@code RepeatedScopeStats.of(model)} (spec §3, "Repeated scopes",
 * #67; written since #263): always written, after {@code missing}, {@code []} when the recording
 * has no scope key with two or more instances, otherwise one object per group in the order {@code
 * of} returns them (instance count, largest first, then key), each with its task rows in order of
 * first appearance; this writer sorts nothing. The numbers are the ones the report's "Repeated
 * scopes" section shows, computed once here so that a reader (the plugin's "Tasks" view) computes
 * no statistic of its own. Every key is always written. Durations are integer nanoseconds under
 * {@code durationNanos}: {@code n} is how many values the percentiles are over (a group's instances
 * with a {@code closeTime}, a task row's succeeded runs), and a percentile with too few values for
 * it is {@code null} (p50 and max from 1, p95 from 5, p99 from 100). {@code key} is the scope key,
 * a nested scope's after its parent's and {@code " › "}; {@code label} is what the report shows for
 * a task row. The row's internal matching key is not written; {@code callSite} (#274) is the call
 * site the key is made from, in the shape of a task's, and {@code null} for a row keyed by a name
 * or by no name.
 *
 * <p>{@code callSite.className} is the fully qualified JVM binary name of the class, uncut ({@code
 * com.acme.Plain$Named}), as recorded in {@code callSiteClassName}; it is not the simple name.
 * {@code callSite} is {@code null} for a recording without the {@code callSite*} fields or with
 * them unset.
 *
 * <p>{@code joiner} is {@link ScopeRecord#joiner()} (#156): the joiner the scope was opened with,
 * {@code Joiner.<factory>} for one of the JDK's own and otherwise its binary class name, and {@code
 * null} for a scope whose {@code ScopeOpened} does not name one, which includes every scope of a
 * recording made before the field existed. It sits after {@code ownerThreadId}, before {@code
 * openTime}.
 *
 * <p>{@code cancelTime} is {@link ScopeRecord#cancelTime()}: when the scope's {@code Joiner} first
 * asked to cancel it (its earliest {@code ScopeCancelled} event), an ISO instant like the other
 * times, and {@code null} for a scope with no such event, which includes every scope of a recording
 * made before the event existed. For the causes of #250 it is when the owner entered the {@code
 * close()} in which the JDK cancelled the scope.
 *
 * <p>{@code cancelCause} is {@link ScopeRecord#cancelCause()} (#250), right after {@code
 * cancelTime}: the cause of the scope's earliest {@code ScopeCancelled}, verbatim ({@code joiner},
 * {@code owner-interrupted}, {@code close}, or a value a later version adds), {@code joiner} for an
 * event recorded before the field existed, and {@code null} for a scope with no {@code cancelTime}.
 *
 * <p>{@code timeoutNanos} is {@link ScopeRecord#timeout()} (#66), right after {@code cancelCause}:
 * the timeout the scope was opened with in nanoseconds, {@code 0} for a zero or negative one (which
 * the JDK accepts), and {@code null} when none was recorded: no timeout, a producer that cannot
 * read it ({@code TracedScope}), or a recording made before the field existed.
 *
 * <p>{@code closeTime} is {@code null} for a scope with no {@code ScopeClosed} event, and {@code
 * completionTime} and {@code outcome} are both {@code null} for a task with no completion event
 * (say one still running when the recording was dumped). Such a task's thread is unknown: its
 * {@code threadName} is {@code null} and its {@code threadId} is {@code -1}, since a task's thread
 * is taken from its completion event only (#203). Every key is always written, with {@code null}
 * for a missing value. Strings are JSON-escaped, and {@code /} is written as {@code \/} so the
 * output can sit inside a {@code <script>} element.
 */
public final class TraceModelJson {

  private TraceModelJson() {}

  /**
   * Serialises {@code model} to a JSON string. The result is safe to embed in a {@code <script>}.
   */
  public static String toJson(TraceModel model) {
    var sb = new StringBuilder();
    sb.append("{\"scopes\":[");
    boolean firstScope = true;
    for (var scope : model.scopes()) {
      if (!firstScope) sb.append(',');
      firstScope = false;
      writeScope(sb, scope);
    }
    sb.append("],\"missing\":");
    writeMissing(sb, model.missingEvents());
    sb.append(",\"repeatedScopes\":[");
    boolean firstGroup = true;
    for (var group : RepeatedScopeStats.of(model)) {
      if (!firstGroup) sb.append(',');
      firstGroup = false;
      writeGroup(sb, group);
    }
    sb.append("],");
    fieldInstant(sb, "recordingEnd", model.recordingEnd());
    sb.append('}');
    return sb.toString();
  }

  private static void writeGroup(StringBuilder sb, RepeatedScopeStats.Group group) {
    sb.append('{');
    field(sb, "key", group.key());
    sb.append(',');
    field(sb, "instances", group.instances());
    sb.append(',');
    field(sb, "success", group.success());
    sb.append(',');
    field(sb, "failed", group.failed());
    sb.append(',');
    field(sb, "cancelled", group.cancelled());
    sb.append(',');
    field(sb, "incomplete", group.incomplete());
    sb.append(',');
    writePercentiles(sb, group.duration());
    sb.append(',');
    field(sb, "withCriticalPath", group.withCriticalPath());
    sb.append(",\"tasks\":[");
    boolean firstRow = true;
    for (var row : group.tasks()) {
      if (!firstRow) sb.append(',');
      firstRow = false;
      writeTaskRow(sb, row);
    }
    sb.append("]}");
  }

  // TaskRow.key is a matching key, "not for display": it is deliberately not written.
  private static void writeTaskRow(StringBuilder sb, RepeatedScopeStats.TaskRow row) {
    sb.append('{');
    field(sb, "label", row.label());
    sb.append(',');
    field(sb, "runs", row.runs());
    sb.append(',');
    field(sb, "failed", row.failed());
    sb.append(',');
    field(sb, "cancelled", row.cancelled());
    sb.append(',');
    field(sb, "unfinished", row.unfinished());
    sb.append(',');
    writePercentiles(sb, row.duration());
    sb.append(',');
    field(sb, "critical", row.critical());
    sb.append(",\"callSite\":");
    writeCallSite(sb, row.callSite());
    sb.append('}');
  }

  private static void writePercentiles(StringBuilder sb, RepeatedScopeStats.Percentiles p) {
    sb.append("\"durationNanos\":{");
    field(sb, "n", p.n());
    sb.append(',');
    fieldNullable(sb, "p50", p.p50());
    sb.append(',');
    fieldNullable(sb, "p95", p.p95());
    sb.append(',');
    fieldNullable(sb, "p99", p.p99());
    sb.append(',');
    fieldNullable(sb, "max", p.max());
    sb.append('}');
  }

  private static void writeMissing(StringBuilder sb, MissingEvents missing) {
    sb.append('{');
    field(sb, "scopesWithoutClose", missing.scopesWithoutClose());
    sb.append(',');
    field(sb, "tasksWithoutCompletionInOpenScopes", missing.tasksWithoutCompletionInOpenScopes());
    sb.append(',');
    field(
        sb, "tasksWithoutCompletionInClosedScopes", missing.tasksWithoutCompletionInClosedScopes());
    sb.append(',');
    field(sb, "completionsWithoutFork", missing.completionsWithoutFork());
    sb.append(',');
    field(sb, "scopesWithoutOpen", missing.scopesWithoutOpen());
    sb.append(',');
    field(sb, "eventsWithoutOpen", missing.eventsWithoutOpen());
    sb.append('}');
  }

  private static void writeScope(StringBuilder sb, ScopeRecord scope) {
    sb.append('{');
    field(sb, "scopeId", scope.scopeId());
    sb.append(',');
    field(sb, "name", scope.name());
    sb.append(',');
    field(sb, "ownerThreadName", scope.ownerThreadName());
    sb.append(',');
    field(sb, "ownerThreadId", scope.ownerThreadId());
    sb.append(',');
    field(sb, "joiner", scope.joiner());
    sb.append(',');
    fieldInstant(sb, "openTime", scope.openTime());
    sb.append(',');
    fieldInstant(sb, "closeTime", scope.closeTime());
    sb.append(',');
    fieldInstant(sb, "cancelTime", scope.cancelTime());
    sb.append(',');
    field(sb, "cancelCause", scope.cancelCause());
    sb.append(',');
    fieldNullable(sb, "timeoutNanos", scope.timeout() == null ? null : scope.timeout().toNanos());
    sb.append(',');
    sb.append("\"parent\":");
    if (scope.parent() == null) {
      sb.append("null");
    } else {
      sb.append('{');
      field(sb, "parentScopeId", scope.parent().parentScopeId());
      sb.append(',');
      field(sb, "scopeName", scope.parent().scopeName());
      sb.append(',');
      field(sb, "taskId", scope.parent().taskId());
      sb.append('}');
    }
    sb.append(",\"tasks\":[");
    boolean firstTask = true;
    for (var task : scope.tasks()) {
      if (!firstTask) sb.append(',');
      firstTask = false;
      writeTask(sb, task);
    }
    sb.append("]}");
  }

  private static void writeTask(StringBuilder sb, TaskRecord task) {
    sb.append('{');
    field(sb, "taskId", task.taskId());
    sb.append(',');
    field(sb, "taskName", task.taskName());
    sb.append(',');
    field(sb, "threadName", task.threadName());
    sb.append(',');
    field(sb, "threadId", task.threadId());
    sb.append(',');
    fieldInstant(sb, "forkTime", task.forkTime());
    sb.append(',');
    fieldInstant(sb, "completionTime", task.completionTime());
    sb.append(',');
    sb.append("\"outcome\":");
    writeOutcome(sb, task.outcome());
    sb.append(',');
    sb.append("\"callSite\":");
    writeCallSite(sb, task.callSite());
    sb.append('}');
  }

  private static void writeCallSite(StringBuilder sb, CallSite callSite) {
    if (callSite == null) {
      sb.append("null");
      return;
    }
    sb.append('{');
    field(sb, "className", callSite.className());
    sb.append(',');
    field(sb, "methodName", callSite.methodName());
    sb.append(',');
    sb.append("\"line\":").append(callSite.line() == null ? "null" : callSite.line());
    sb.append('}');
  }

  private static void writeOutcome(StringBuilder sb, TaskOutcome outcome) {
    if (outcome == null) {
      sb.append("null");
      return;
    }
    switch (outcome) {
      case TaskOutcome.Success s -> sb.append("{\"type\":\"success\"}");
      case TaskOutcome.Failed f -> {
        sb.append("{\"type\":\"failed\",");
        field(sb, "exceptionType", f.exceptionType());
        sb.append(',');
        field(sb, "exceptionMessage", f.exceptionMessage());
        sb.append(',');
        field(sb, "stackTrace", f.stackTrace());
        sb.append('}');
      }
      case TaskOutcome.Cancelled c -> sb.append("{\"type\":\"cancelled\"}");
    }
  }

  private static void field(StringBuilder sb, String key, String value) {
    sb.append('"').append(key).append("\":");
    if (value == null) {
      sb.append("null");
    } else {
      sb.append('"').append(escape(value)).append('"');
    }
  }

  private static void field(StringBuilder sb, String key, long value) {
    sb.append('"').append(key).append("\":").append(value);
  }

  private static void fieldNullable(StringBuilder sb, String key, Long value) {
    sb.append('"').append(key).append("\":").append(value == null ? "null" : value.toString());
  }

  private static void fieldInstant(StringBuilder sb, String key, Instant value) {
    sb.append('"').append(key).append("\":");
    if (value == null) sb.append("null");
    else sb.append('"').append(value.toString()).append('"');
  }

  private static String escape(String s) {
    var out = new StringBuilder(s.length() + 8);
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        // Escape forward slash to keep "</script>" from terminating an embedding script tag.
        case '/' -> out.append("\\/");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }
}
