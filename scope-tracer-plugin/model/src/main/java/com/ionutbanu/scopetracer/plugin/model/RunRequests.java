package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The live "Run with Scope Tracer" requests, one per run configuration (#238). The glue looks a
 * request up by its configuration (the program patcher) or by its id alone (the Gradle task manager
 * extension, which has no project to ask), and each request has an owner, its project, whose
 * closing removes every request it owns ({@link #removeOwnedBy}). The request id and the owner come
 * from the functions given to it, so this names no IntelliJ type. Thread-safe.
 *
 * @param <K> the key, a run configuration.
 * @param <R> a request.
 */
public final class RunRequests<K, R> {

  /** A request and the key it was registered under. */
  public record Entry<K, R>(K key, R request) {}

  private final Map<K, R> requests = new ConcurrentHashMap<>();
  private final Function<? super R, String> requestId;
  private final Function<? super R, ?> owner;

  /**
   * @param requestId a request's id, for {@link #byRequestId}.
   * @param owner a request's owner, for {@link #removeOwnedBy}; compared with {@code equals}.
   */
  public RunRequests(Function<? super R, String> requestId, Function<? super R, ?> owner) {
    this.requestId = Objects.requireNonNull(requestId);
    this.owner = Objects.requireNonNull(owner);
  }

  /** Registers {@code request} for {@code key}, returning the request it replaces, or null. */
  public R register(K key, R request) {
    return requests.put(key, request);
  }

  /** The request registered for {@code key}, or null. */
  public R get(K key) {
    return requests.get(key);
  }

  /** The registered request with id {@code id}, or null. */
  public R byRequestId(String id) {
    if (id == null) {
      return null;
    }
    for (var request : requests.values()) {
      if (id.equals(requestId.apply(request))) {
        return request;
      }
    }
    return null;
  }

  /** The key {@code request} is registered under, or null if it is not registered. */
  public K keyOf(R request) {
    for (var entry : requests.entrySet()) {
      if (entry.getValue() == request) {
        return entry.getKey();
      }
    }
    return null;
  }

  /**
   * Removes {@code request} if it is the very one (by identity) registered for {@code key}; a newer
   * request of the same key stays. Returns whether it was removed.
   */
  public boolean remove(K key, R request) {
    if (key == null || request == null) {
      return false;
    }
    var removed = new boolean[1];
    requests.computeIfPresent(
        key,
        (k, current) -> {
          if (current != request) {
            return current;
          }
          removed[0] = true;
          return null;
        });
    return removed[0];
  }

  /**
   * Removes every request of {@code owner} and returns them with their keys. Each request is
   * returned by one call only, even when two calls race; another owner's requests stay.
   */
  public List<Entry<K, R>> removeOwnedBy(Object owner) {
    var removed = new ArrayList<Entry<K, R>>();
    for (var entry : requests.entrySet()) {
      var request = entry.getValue();
      if (Objects.equals(this.owner.apply(request), owner) && remove(entry.getKey(), request)) {
        removed.add(new Entry<>(entry.getKey(), request));
      }
    }
    return List.copyOf(removed);
  }
}
