package com.ionutbanu.scopetracer.agent;

import java.nio.file.Path;
import java.util.concurrent.StructuredTaskScope;
import jdk.jfr.Recording;

/**
 * Test subject for #116: records many scopes, stops the recording (which starts the report on a
 * background thread) and leaves at once. {@code args[0]} is the recording, {@code args[1]} the
 * number of scopes, {@code args[2]} is {@code return} or {@code exit}.
 */
public final class AutoHtmlExitSubject {

  private AutoHtmlExitSubject() {}

  public static void main(String[] args) throws Exception {
    Path dest = Path.of(args[0]);
    int scopes = Integer.parseInt(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.setDestination(dest);
      recording.start();
      for (int i = 0; i < scopes; i++) {
        try (var scope = StructuredTaskScope.open()) {
          scope.fork(() -> "ok");
          scope.join();
        }
      }
      recording.stop();
    }
    if (args[2].equals("exit")) System.exit(7);
  }
}
