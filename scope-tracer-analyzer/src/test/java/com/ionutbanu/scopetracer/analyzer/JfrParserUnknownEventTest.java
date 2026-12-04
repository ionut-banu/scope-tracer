package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import java.nio.file.Path;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A {@code com.ionutbanu.scopetracer.*} event type this analyzer does not know is skipped whatever
 * fields it has (#147, spec §2): a recording from a newer version still parses.
 */
class JfrParserUnknownEventTest {

  @TempDir Path tempDir;

  /** A future event type with none of the shared fields: no scopeId, scopeName, taskId. */
  @Name("com.ionutbanu.scopetracer.FutureNoSharedFields")
  static final class FutureBare extends Event {
    String note;
  }

  /** A future event type with the shared fields, for a scope the recording has events for. */
  @Name("com.ionutbanu.scopetracer.FutureWithScope")
  static final class FutureScoped extends Event {
    long scopeId;
    String scopeName;
    long taskId;
    String threadName;
  }

  private Path record() throws Exception {
    var jfr = tempDir.resolve("future.jfr");
    try (var rec = new Recording()) {
      rec.enable("com.ionutbanu.scopetracer.ScopeOpened").withoutStackTrace();
      rec.enable("com.ionutbanu.scopetracer.ScopeClosed").withoutStackTrace();
      rec.enable("com.ionutbanu.scopetracer.FutureNoSharedFields").withoutStackTrace();
      rec.enable("com.ionutbanu.scopetracer.FutureWithScope").withoutStackTrace();
      rec.start();
      var opened = new ScopeOpenedEvent();
      opened.scopeId = 1;
      opened.scopeName = "s";
      opened.taskId = 0;
      opened.threadName = "main";
      opened.commit();
      {
        var bare = new FutureBare();
        bare.note = "x";
        bare.commit();
        var scoped = new FutureScoped();
        scoped.scopeId = 99;
        scoped.scopeName = "ghost";
        scoped.threadName = "main";
        scoped.commit();
      }
      var closed = new ScopeClosedEvent();
      closed.scopeId = 1;
      closed.scopeName = "s";
      closed.taskId = 0;
      closed.threadName = "main";
      closed.commit();
      rec.stop();
      rec.dump(jfr);
    }
    return jfr;
  }

  @Test
  void unknownEventsWithoutSharedFieldsAreSkipped() throws Exception {
    var parsed = JfrParser.parseCounting(record());

    assertThat(parsed.model().scopes()).hasSize(1);
    assertThat(parsed.model().scopes().getFirst().name()).isEqualTo("s");
    assertThat(parsed.scopeTracerEvents()).isEqualTo(2);
  }

  @Test
  void unknownEventsChangeNothingInTheModel() throws Exception {
    var with = JfrParser.parse(record());

    assertThat(with.scopes()).hasSize(1);
    assertThat(with.scopes().getFirst().tasks()).isEmpty();
    assertThat(with.scopes().getFirst().closeTime()).isNotNull();
    assertThat(with.missingEvents()).isEqualTo(MissingEvents.NONE);
  }
}
