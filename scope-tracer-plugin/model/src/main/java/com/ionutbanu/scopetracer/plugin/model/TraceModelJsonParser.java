package com.ionutbanu.scopetracer.plugin.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;

/**
 * Parses the JSON produced by {@code scope-tracer-analyzer}'s {@code --format=json} CLI mode
 * (schema documented on {@code TraceModelJson} in the analyzer module) into plugin-local records.
 * Deliberately independent of any scope-tracer class: JSON is the only coupling, since the analyzer
 * is compiled with {@code --enable-preview} and its classes can never load inside the IDE's own JVM
 * (JBR 25 in IntelliJ IDEA 2026.3, which rejects class-file major 71, the analyzer's Java 27).
 *
 * <p>The top-level {@code missing} object (#68) maps onto {@link PluginMissingEvents}; a JSON
 * without it, from an analyzer older than that key, parses with {@code missing} {@code null}. The
 * top-level {@code repeatedScopes} array (#263) maps onto {@link PluginRepeatedScope}, {@link
 * PluginRepeatedTask} and {@link PluginPercentiles} by key name; a JSON without it parses with
 * {@code repeatedScopes} {@code null}, and {@code []} as an empty list. Each scope's {@code joiner}
 * (#156) maps onto {@link PluginScopeRecord#joiner()} by name: a string, or {@code null} for a JSON
 * {@code null} and for a JSON without the key, from an analyzer older than it. Each scope's {@code
 * cancelCause} (#250) maps onto {@link PluginScopeRecord#cancelCause()} by name; a scope with a
 * {@code cancelTime} and no {@code cancelCause}, from an analyzer older than that key, gets {@code
 * joiner}, the only cause there was. Each scope's {@code timeoutNanos} (#66) maps onto {@link
 * PluginScopeRecord#timeoutNanos()} by name, {@code null} for a JSON {@code null} and for a JSON
 * without the key. Each scope's {@code joinOutcome}, {@code joinExceptionType} and {@code
 * joinTimedOut} (#399) map onto the components of those names, {@code null} for a JSON {@code null}
 * and for a JSON without the keys. The top-level {@code recordingEnd} (#251) maps onto {@link
 * PluginTraceModel#recordingEnd()} by name, {@code null} for a JSON without it. The top-level
 * {@code kinds} array and {@code slowCancelNanos} (#393) map onto {@link PluginKind} and the
 * records it holds, and {@link PluginTraceModel#slowCancelNanos()}, by name; both are {@code null}
 * for a JSON without them. A finding becomes the {@link PluginFinding} its {@code type} names, and
 * an unknown {@code type} is rejected, as an unknown outcome type is.
 */
public final class TraceModelJsonParser {

  private static final Gson GSON =
      new GsonBuilder()
          .registerTypeAdapter(
              Instant.class, (JsonDeserializer<Instant>) TraceModelJsonParser::parseInstant)
          .registerTypeAdapter(
              PluginTaskOutcome.class,
              (JsonDeserializer<PluginTaskOutcome>) TraceModelJsonParser::parseOutcome)
          .registerTypeAdapter(
              PluginFinding.class,
              (JsonDeserializer<PluginFinding>) TraceModelJsonParser::parseFinding)
          .registerTypeAdapter(
              CallSite.class, (JsonDeserializer<CallSite>) TraceModelJsonParser::parseCallSite)
          .create();

  private TraceModelJsonParser() {}

  /**
   * @throws JsonParseException when the text is not the analyzer's trace JSON, including when it is
   *     empty, blank, {@code null} or an object without {@code scopes}: an analyzer that exits 0
   *     but writes no trace is a failure, not an empty trace ({@code {"scopes":[]}} is that).
   */
  public static PluginTraceModel parse(String json) {
    var model = GSON.fromJson(json, PluginTraceModel.class);
    if (model == null || model.scopes() == null) {
      throw new JsonParseException(
          "The analyzer wrote no trace: its JSON output was empty or had no \"scopes\".");
    }
    if (model.scopes().stream().noneMatch(TraceModelJsonParser::needsJoinerCause)) {
      return model;
    }
    var scopes = new ArrayList<PluginScopeRecord>(model.scopes().size());
    for (var s : model.scopes()) {
      scopes.add(needsJoinerCause(s) ? withJoinerCause(s) : s);
    }
    return new PluginTraceModel(
        scopes,
        model.missing(),
        model.repeatedScopes(),
        model.recordingEnd(),
        model.kinds(),
        model.slowCancelNanos());
  }

  /** A scope with a {@code cancelTime} and no {@code cancelCause}: JSON from before #250. */
  private static boolean needsJoinerCause(PluginScopeRecord s) {
    return s != null && s.cancelTime() != null && s.cancelCause() == null;
  }

  private static PluginScopeRecord withJoinerCause(PluginScopeRecord s) {
    return new PluginScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.parent(),
        s.tasks(),
        s.cancelTime(),
        s.joiner(),
        "joiner",
        s.timeoutNanos(),
        s.joinOutcome(),
        s.joinExceptionType(),
        s.joinTimedOut());
  }

  private static Instant parseInstant(JsonElement json, Type type, JsonDeserializationContext ctx) {
    if (json == null || json.isJsonNull()) {
      return null;
    }
    return Instant.parse(json.getAsString());
  }

  private static PluginTaskOutcome parseOutcome(
      JsonElement json, Type type, JsonDeserializationContext ctx) {
    if (json == null || json.isJsonNull()) {
      return null;
    }
    JsonObject obj = json.getAsJsonObject();
    String outcomeType = obj.get("type").getAsString();
    return switch (outcomeType) {
      case "success" -> new PluginTaskOutcome.Success();
      case "cancelled" -> new PluginTaskOutcome.Cancelled();
      case "failed" ->
          new PluginTaskOutcome.Failed(
              stringOrNull(obj, "exceptionType"),
              stringOrNull(obj, "exceptionMessage"),
              stringOrNull(obj, "stackTrace"));
      default -> throw new JsonParseException("Unknown task outcome type: " + outcomeType);
    };
  }

  private static PluginFinding parseFinding(
      JsonElement json, Type type, JsonDeserializationContext ctx) {
    String findingType = stringOrNull(json.getAsJsonObject(), "type");
    Class<? extends PluginFinding> record =
        switch (findingType) {
          case "failedSameWay" -> PluginFinding.FailedSameWay.class;
          case "ignoredCancel" -> PluginFinding.IgnoredCancel.class;
          case "hitDeadline" -> PluginFinding.HitDeadline.class;
          case "hiddenFailure" -> PluginFinding.HiddenFailure.class;
          case "unfinished" -> PluginFinding.Unfinished.class;
          case "slowest" -> PluginFinding.Slowest.class;
          case "failedButAnswered" -> PluginFinding.FailedButAnswered.class;
          case null, default ->
              throw new JsonParseException("Unknown finding type: " + findingType);
        };
    return ctx.deserialize(json, record);
  }

  /**
   * The structured {@code callSite} object: {@code className} is the fully qualified binary name,
   * so the call site is {@linkplain CallSite#exact() exact}. The JSON shape is unchanged.
   */
  private static CallSite parseCallSite(
      JsonElement json, Type type, JsonDeserializationContext ctx) {
    if (json == null || json.isJsonNull()) {
      return null;
    }
    JsonObject obj = json.getAsJsonObject();
    var line = obj.get("line");
    return CallSite.exact(
        stringOrNull(obj, "className"),
        stringOrNull(obj, "methodName"),
        (line == null || line.isJsonNull()) ? null : line.getAsInt());
  }

  private static String stringOrNull(JsonObject obj, String key) {
    var element = obj.get(key);
    return (element == null || element.isJsonNull()) ? null : element.getAsString();
  }
}
