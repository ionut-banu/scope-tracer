package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.plugin.model.RunRequests.Entry;
import org.junit.jupiter.api.Test;

class RunRequestsTest {

  /** A request: equal records are still different requests to the registry. */
  private record Request(String id, String owner) {}

  private final RunRequests<String, Request> requests =
      new RunRequests<>(Request::id, Request::owner);

  @Test
  void registerReturnsTheRequestItReplaces() {
    var first = new Request("a", "p1");
    var second = new Request("b", "p1");

    assertThat(requests.register("Sleeper", first)).isNull();
    assertThat(requests.register("Sleeper", second)).isSameAs(first);
    assertThat(requests.get("Sleeper")).isSameAs(second);
    assertThat(requests.byRequestId("a")).isNull();
    assertThat(requests.byRequestId("b")).isSameAs(second);
  }

  @Test
  void aRequestIsFoundByItsIdAndItsKey() {
    var sleeper = new Request("a", "p1");
    var other = new Request("b", "p2");
    requests.register("Sleeper", sleeper);
    requests.register("Other", other);

    assertThat(requests.byRequestId("b")).isSameAs(other);
    assertThat(requests.byRequestId("c")).isNull();
    assertThat(requests.byRequestId(null)).isNull();
    assertThat(requests.keyOf(sleeper)).isEqualTo("Sleeper");
    assertThat(requests.keyOf(new Request("a", "p1"))).isNull();
    assertThat(requests.get("Nothing")).isNull();
  }

  @Test
  void removeRemovesOnlyThatExactRequest() {
    var first = new Request("a", "p1");
    var replacing = new Request("b", "p1");
    requests.register("Sleeper", first);
    requests.register("Sleeper", replacing);

    // The replaced request's late release leaves the newer one in place.
    assertThat(requests.remove("Sleeper", first)).isFalse();
    assertThat(requests.get("Sleeper")).isSameAs(replacing);
    // An equal but different request is not the registered one.
    assertThat(requests.remove("Sleeper", new Request("b", "p1"))).isFalse();
    assertThat(requests.remove("Other", replacing)).isFalse();
    assertThat(requests.get("Sleeper")).isSameAs(replacing);

    assertThat(requests.remove("Sleeper", replacing)).isTrue();
    assertThat(requests.get("Sleeper")).isNull();
    assertThat(requests.remove("Sleeper", replacing)).isFalse();
  }

  @Test
  void removingAnOwnersRequestsReturnsExactlyThoseOnceAndLeavesTheOthers() {
    var sleeper = new Request("a", "p1");
    var test = new Request("b", "p1");
    var otherProject = new Request("c", "p2");
    requests.register("Sleeper", sleeper);
    requests.register("SleeperTest", test);
    requests.register("OtherSleeper", otherProject);

    assertThat(requests.removeOwnedBy("p1"))
        .containsExactlyInAnyOrder(
            new Entry<>("Sleeper", sleeper), new Entry<>("SleeperTest", test));

    assertThat(requests.get("Sleeper")).isNull();
    assertThat(requests.byRequestId("a")).isNull();
    assertThat(requests.byRequestId("b")).isNull();
    assertThat(requests.byRequestId("c")).isSameAs(otherProject);
    assertThat(requests.get("OtherSleeper")).isSameAs(otherProject);

    assertThat(requests.removeOwnedBy("p1")).isEmpty();
    assertThat(requests.byRequestId("c")).isSameAs(otherProject);
  }

  @Test
  void anOwnerWithNoRequestsRemovesNothing() {
    requests.register("Sleeper", new Request("a", "p1"));

    assertThat(requests.removeOwnedBy("p2")).isEmpty();
    assertThat(requests.byRequestId("a")).isNotNull();
  }
}
