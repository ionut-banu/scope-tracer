package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.QuadraticNestingReference.CompletionData;
import com.ionutbanu.scopetracer.analyzer.QuadraticNestingReference.ForkData;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeNesting} on plain values: the same parents as the old pairwise detection ({@link
 * QuadraticNestingReference}) on generated inputs, the tie-break, and the amount of work on a large
 * input, counted rather than timed.
 */
class ScopeNestingTest {

  private static final long SEED = 0x5C09E92L;
  private static final int CASES = 2_000;
  private static final int MAX_SCOPES = 40;

  // --- differential test against the old algorithm ---

  /**
   * On every generated input, in which no thread id executes more than one task, the linear
   * detector finds exactly the parents the old pairwise one did. The generator is also checked to
   * have produced every shape the comparison is about at least once over the run.
   */
  @Test
  void findsTheSameParentsAsTheQuadraticReference() {
    var coverage = new HashMap<String, Integer>();
    for (int caseNo = 0; caseNo < CASES; caseNo++) {
      var input = new Generator(new Random(SEED + caseNo), coverage).generate();

      var expected = input.runReference();
      var actual = input.runLinear();

      assertThat(actual.parents())
          .as("seed %d, case %d: %s", SEED, caseNo, input)
          .isEqualTo(expected);
    }

    assertThat(coverage.keySet())
        .as("shapes the generator produced over %d cases", CASES)
        .containsExactlyInAnyOrder(
            "nested one level",
            "nested two levels",
            "scopes sharing a name",
            "platform thread owning several scopes",
            "task thread opening two scopes",
            "missing close on a child",
            "missing close on a parent",
            "task without completion",
            "completion without fork",
            "parent scope without open",
            "completion thread id -1",
            "owner thread id -1",
            "child opened at its task's fork",
            "child closed at its task's completion",
            "child outside its task's window",
            "task completing on its own scope's owner thread");
  }

  // --- tie-break ---

  /**
   * Two tasks completed on one thread id both enclose a scope opened on it: the parent is the one
   * with the smallest {@code scopeId}, then the smallest {@code taskId}, whatever the input order.
   * Scope ids 17 and 3 are chosen so that a default-capacity {@code HashMap} iterates 17 first.
   */
  @Test
  void whenSeveralTasksQualifyTheSmallestScopeIdThenTaskIdWins() {
    var scopes =
        List.of(
            new ScopeNesting.Scope(17, "seventeen", 1, at(0), at(100)),
            new ScopeNesting.Scope(3, "three", 2, at(0), at(100)),
            new ScopeNesting.Scope(40, "child", 9, at(20), at(30)));
    var t17 = new ScopeNesting.Task(17, 1, at(10), at(50), 9);
    var t3b = new ScopeNesting.Task(3, 8, at(10), at(60), 9);
    var t3a = new ScopeNesting.Task(3, 2, at(10), at(70), 9);

    for (var tasks :
        List.of(List.of(t17, t3b, t3a), List.of(t3a, t3b, t17), List.of(t3b, t17, t3a))) {
      var result = ScopeNesting.detect(scopes, tasks);
      assertThat(result.parents()).containsOnlyKeys(40L);
      assertThat(result.parents().get(40L)).isEqualTo(new ParentRef(3, "three", 2));
    }
  }

  // --- amount of work, counted ---

  /**
   * 300,000 scopes: 100,000 roots whose one task opens a child, every second child's task opening a
   * grandchild, and 50,000 roots with two tasks and no children. Every task runs on its own thread
   * id; the roots are owned by one thread that runs no task. Every child and grandchild gets the
   * task that opened it, no root gets a parent, and the detector tests containment no more often
   * than there are scopes.
   */
  @Test
  void threeHundredThousandScopesAreNestedWithNoMoreContainmentTestsThanScopes() {
    var scopes = new ArrayList<ScopeNesting.Scope>();
    var tasks = new ArrayList<ScopeNesting.Task>();
    var expected = new HashMap<Long, ParentRef>();
    var roots = new ArrayList<Long>();
    long mainThread = 1;
    long nextThread = 100;
    long nextScope = 1;

    for (int i = 0; i < 100_000; i++) {
      long t = i * 100L;
      long root = nextScope++;
      long child = nextScope++;
      long rootTaskThread = nextThread++;
      long childTaskThread = nextThread++;
      roots.add(root);
      scopes.add(new ScopeNesting.Scope(root, "root", mainThread, at(t), at(t + 11)));
      tasks.add(new ScopeNesting.Task(root, 1, at(t + 1), at(t + 10), rootTaskThread));
      scopes.add(new ScopeNesting.Scope(child, "child", rootTaskThread, at(t + 2), at(t + 9)));
      tasks.add(new ScopeNesting.Task(child, 1, at(t + 3), at(t + 8), childTaskThread));
      expected.put(child, new ParentRef(root, "root", 1));
      if (i % 2 == 0) {
        long grandchild = nextScope++;
        scopes.add(
            new ScopeNesting.Scope(
                grandchild, "grandchild", childTaskThread, at(t + 4), at(t + 7)));
        tasks.add(new ScopeNesting.Task(grandchild, 1, at(t + 5), at(t + 6), nextThread++));
        expected.put(grandchild, new ParentRef(child, "child", 1));
      }
    }
    for (int i = 0; i < 50_000; i++) {
      long t = 10_000_000L + i * 100L;
      long root = nextScope++;
      roots.add(root);
      scopes.add(new ScopeNesting.Scope(root, "pair", mainThread, at(t), at(t + 5)));
      tasks.add(new ScopeNesting.Task(root, 1, at(t + 1), at(t + 3), nextThread++));
      tasks.add(new ScopeNesting.Task(root, 2, at(t + 2), at(t + 4), nextThread++));
    }
    assertThat(scopes).hasSize(300_000);

    var result = ScopeNesting.detect(scopes, tasks);

    assertThat(result.parents()).hasSize(expected.size()).isEqualTo(expected);
    assertThat(roots).allSatisfy(id -> assertThat(result.parents()).doesNotContainKey(id));
    assertThat(result.containmentTests())
        .isGreaterThanOrEqualTo(expected.size())
        .isLessThanOrEqualTo(scopes.size());
  }

  // --- generator ---

  private static Instant at(long nanos) {
    return Instant.EPOCH.plusNanos(nanos);
  }

  private static final class GenScope {
    long id;
    String name;
    long owner;
    long open;
    Long close;
    boolean hasOpen = true;
    boolean isChild;
    boolean hasChildren;
  }

  private static final class GenTask {
    long scopeId;
    long taskId;
    Long fork;
    Long done;
    long thread;
  }

  /**
   * Builds one input: up to {@link #MAX_SCOPES} scopes in trees up to two levels deep, then removes
   * or changes some events the way a lost event or a missing thread would. Every task gets its own
   * thread id; root scopes are owned by a fresh thread or by one of three "pool" threads that own
   * their scopes one after the other and run no task.
   */
  private static final class Generator {
    private static final String[] NAMES = {"alpha", "beta", "gamma", "shared", "shared"};

    private final Random random;
    private final Map<String, Integer> coverage;
    private final List<GenScope> scopes = new ArrayList<>();
    private final List<GenTask> tasks = new ArrayList<>();
    private final Set<Long> usedScopeIds = new HashSet<>();
    private final Map<Long, Long> poolFreeAt = new HashMap<>();
    private long nextThread = 1_000;

    Generator(Random random, Map<String, Integer> coverage) {
      this.random = random;
      this.coverage = coverage;
    }

    private void saw(String shape) {
      coverage.merge(shape, 1, Integer::sum);
    }

    Input generate() {
      int roots = 1 + random.nextInt(4);
      for (int i = 0; i < roots && scopes.size() < MAX_SCOPES; i++) {
        long owner;
        long start;
        if (random.nextInt(3) == 0) {
          owner = 1 + random.nextInt(3);
          start = poolFreeAt.getOrDefault(owner, (long) random.nextInt(20)) + random.nextInt(3);
          if (poolFreeAt.containsKey(owner)) saw("platform thread owning several scopes");
        } else {
          owner = nextThread++;
          start = random.nextInt(50);
        }
        int rootIndex = scopes.size();
        int firstTaskIndex = tasks.size();
        long end = scope(owner, start, 0);
        if (owner < 1_000) {
          poolFreeAt.put(owner, end);
        } else if (random.nextInt(10) == 0) {
          // not what StructuredTaskScope does, but a scope is never its own task's child
          var root = scopes.get(rootIndex);
          var task = tasks.get(firstTaskIndex);
          task.thread = owner;
          task.fork = root.open;
          root.close = random.nextBoolean() ? null : task.done;
          saw("task completing on its own scope's owner thread");
        }
      }
      perturb();
      return new Input(scopes, tasks);
    }

    /** One scope opened on {@code owner} at {@code start}; returns its close time. */
    private long scope(long owner, long start, int depth) {
      var scope = new GenScope();
      long id;
      do {
        id = 1 + random.nextInt(500);
      } while (!usedScopeIds.add(id));
      scope.id = id;
      scope.name = NAMES[random.nextInt(NAMES.length)];
      scope.owner = owner;
      scope.open = start;
      scope.isChild = depth > 0;
      scopes.add(scope);
      if (depth == 1) saw("nested one level");
      if (depth == 2) saw("nested two levels");

      long latest = start;
      int taskCount = 1 + random.nextInt(3);
      for (int t = 1; t <= taskCount; t++) {
        var task = new GenTask();
        task.scopeId = id;
        task.taskId = t;
        task.thread = nextThread++;
        long fork = start + random.nextInt(3);
        task.fork = fork;
        tasks.add(task);

        long now = fork;
        int children = depth < 2 ? random.nextInt(3) : 0;
        for (int c = 0; c < children && scopes.size() < MAX_SCOPES; c++) {
          long childStart = now;
          if (c == 0 && random.nextInt(5) == 0) {
            saw("child opened at its task's fork");
          } else {
            childStart += 1 + random.nextInt(3);
          }
          now = scope(task.thread, childStart, depth + 1);
          scope.hasChildren = true;
          if (c == 1) saw("task thread opening two scopes");
        }
        long done = now;
        if (now == fork || random.nextInt(5) != 0) {
          done += 1 + random.nextInt(3);
        } else {
          saw("child closed at its task's completion");
        }
        task.done = done;
        latest = Math.max(latest, done);
      }
      scope.close = latest + random.nextInt(3);
      return scope.close;
    }

    private void perturb() {
      var names = new HashMap<String, Integer>();
      for (var scope : scopes) names.merge(scope.name, 1, Integer::sum);
      if (names.values().stream().anyMatch(n -> n > 1)) saw("scopes sharing a name");

      for (var scope : scopes) {
        if (random.nextInt(10) == 0) {
          scope.close = null;
          if (scope.isChild) saw("missing close on a child");
          if (scope.hasChildren) saw("missing close on a parent");
        }
        if (scope.hasChildren && random.nextInt(10) == 0) {
          scope.hasOpen = false;
          saw("parent scope without open");
        }
        if (random.nextInt(25) == 0) {
          scope.owner = -1;
          saw("owner thread id -1");
        }
        if (scope.isChild && random.nextInt(25) == 0) {
          // a child seen outside its task's lifetime: it can only be a root
          if (random.nextBoolean()) {
            scope.open -= 5;
          } else if (scope.close != null) {
            scope.close += 50;
          }
          saw("child outside its task's window");
        }
      }
      for (var task : tasks) {
        int roll = random.nextInt(25);
        if (roll < 2) {
          task.done = null;
          task.thread = -1;
          saw("task without completion");
        } else if (roll == 2) {
          task.fork = null;
          saw("completion without fork");
        } else if (roll == 3) {
          task.thread = -1;
          saw("completion thread id -1");
        }
      }
    }
  }

  /** One generated input, in the shape of each detector's parameters. */
  private record Input(List<GenScope> scopes, List<GenTask> tasks) {

    Map<Long, ParentRef> runReference() {
      var scopeOpens = new LinkedHashMap<Long, Instant>();
      var scopeCloses = new HashMap<Long, Instant>();
      var scopeOwnerThreadIds = new HashMap<Long, Long>();
      var scopeNames = new HashMap<Long, String>();
      var forks = new HashMap<Long, Map<Long, ForkData>>();
      var completions = new HashMap<Long, Map<Long, CompletionData>>();
      for (var scope : scopes) {
        if (scope.close != null) scopeCloses.put(scope.id, at(scope.close));
        if (!scope.hasOpen) continue;
        scopeOpens.put(scope.id, at(scope.open));
        scopeOwnerThreadIds.put(scope.id, scope.owner);
        scopeNames.put(scope.id, scope.name);
      }
      for (var task : tasks) {
        if (task.fork != null) {
          forks
              .computeIfAbsent(task.scopeId, k -> new HashMap<>())
              .put(task.taskId, new ForkData(at(task.fork)));
        }
        if (task.done != null) {
          completions
              .computeIfAbsent(task.scopeId, k -> new HashMap<>())
              .put(task.taskId, new CompletionData(at(task.done), task.thread));
        }
      }
      return QuadraticNestingReference.detectNesting(
          scopeOpens, scopeCloses, scopeOwnerThreadIds, forks, completions, scopeNames);
    }

    ScopeNesting.Result runLinear() {
      var nestingScopes = new ArrayList<ScopeNesting.Scope>();
      for (var scope : scopes) {
        if (!scope.hasOpen) continue;
        nestingScopes.add(
            new ScopeNesting.Scope(
                scope.id,
                scope.name,
                scope.owner,
                at(scope.open),
                scope.close != null ? at(scope.close) : null));
      }
      var nestingTasks = new ArrayList<ScopeNesting.Task>();
      for (var task : tasks) {
        nestingTasks.add(
            new ScopeNesting.Task(
                task.scopeId,
                task.taskId,
                task.fork != null ? at(task.fork) : null,
                task.done != null ? at(task.done) : null,
                task.thread));
      }
      return ScopeNesting.detect(nestingScopes, nestingTasks);
    }

    @Override
    public String toString() {
      var text = new StringBuilder();
      for (var scope : scopes) {
        text.append(
            String.format(
                "%nscope %d %s owner=%d open=%s close=%s",
                scope.id, scope.name, scope.owner, scope.hasOpen ? scope.open : "-", scope.close));
      }
      for (var task : tasks) {
        text.append(
            String.format(
                "%ntask %d/%d fork=%s done=%s thread=%d",
                task.scopeId, task.taskId, task.fork, task.done, task.thread));
      }
      return text.toString();
    }
  }
}
