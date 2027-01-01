package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** A scope with one task id twice is refused (#442). */
class HtmlRendererDuplicateTaskIdTest {

  private static final Duration SLOW = Duration.ofMillis(100);

  @Test
  void everyOverloadRefusesItAtEverySize() {
    for (int runs : new int[] {1, 12, 13}) {
      // The bad scope is the last run, which a condensed report can leave out
      var scopes = roots(runs - 1);
      scopes.add(scope(99, null, 7, 7));
      var model = new TraceModel(scopes);

      refused(() -> HtmlRenderer.render(model));
      refused(() -> HtmlRenderer.render(model, SLOW));
      refused(() -> HtmlRenderer.render(model, SLOW, 1));
      refused(() -> HtmlRenderer.report(model));
      refused(() -> HtmlRenderer.report(model, SLOW, 1));
    }
  }

  @Test
  void aNestedScopeIsRefusedToo() {
    var scopes = roots(1);
    scopes.add(scope(99, new ScopeRecord.ParentRef(1, "s1", 1), 7, 7));

    refused(() -> HtmlRenderer.render(new TraceModel(scopes)));
  }

  @Test
  void twoScopesMayEachHaveATaskOfOneId() {
    var scopes = roots(2);
    scopes.add(scope(99, new ScopeRecord.ParentRef(1, "s1", 1), 1));

    assertThat(HtmlRenderer.report(new TraceModel(scopes)).runs()).isEqualTo(2);
  }

  private static void refused(ThrowingCallable render) {
    assertThatThrownBy(render)
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("scope s99 (scopeId 99) has two tasks with taskId 7");
  }

  /** {@code n} root scopes with ids from 1, each with a task 1. */
  private static List<ScopeRecord> roots(int n) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int id = 1; id <= n; id++) scopes.add(scope(id, null, 1));
    return scopes;
  }

  private static ScopeRecord scope(long id, ScopeRecord.ParentRef parent, long... taskIds) {
    var tasks = new ArrayList<TaskRecord>();
    for (long task : taskIds) {
      tasks.add(
          new TaskRecord(task, "t", "w", 101, T0, T0.plusMillis(5), new TaskOutcome.Success()));
    }
    return new ScopeRecord(
        id, "s" + id, "main", 1, T0, T0.plusMillis(9), tasks, parent, null, null, null);
  }
}
