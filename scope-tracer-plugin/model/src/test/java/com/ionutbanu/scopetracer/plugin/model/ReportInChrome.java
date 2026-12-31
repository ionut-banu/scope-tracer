package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * A committed report, the analyzer's own output, loaded in headless Chrome with a script added at
 * its end, for the tests of what the plugin runs in "Timeline" (#235, #445). The script leaves what
 * it saw as JSON in {@code <pre id="timeline-click-result">}.
 *
 * <p>Needs Chrome: {@code $CHROME}, or {@code google-chrome}, {@code chromium} and the like on the
 * {@code PATH} (preinstalled on GitHub's {@code ubuntu-latest}). Without one the test is skipped on
 * a developer's machine, and fails when the {@code CI} environment variable is set, so the CI job
 * cannot pass without having run it.
 */
final class ReportInChrome {

  private static final String GALLERY_PROPERTY = "scopetracer.gallery";
  private static final String EXAMPLE_PROPERTY = "scopetracer.exampleReport";
  private static final Gson GSON = new Gson();

  /** The stub the page calls where the IDE's {@code JBCefJSQuery.inject("msg")} would. */
  static final String BRIDGE =
      "window.cefQuery({request: msg, persistent: false,"
          + " onSuccess: function() {}, onFailure: function() {}});";

  private ReportInChrome() {}

  /**
   * Loads {@code report} at {@code fragment} with {@code addedScript}, which finds what the stub
   * {@link #BRIDGE} calls was sent in {@code window.__sent}.
   */
  static JsonObject run(Path report, String fragment, String addedScript, Path tmp)
      throws IOException, InterruptedException {
    var chrome = chrome();
    // A report's own Content-Security-Policy (#277) would also block the script this test injects;
    // the IDE runs its scripts through executeJavaScript, which a page policy does not
    // restrict the same way, so the policy is stripped here and only what the scripts do is tested.
    var html =
        Files.readString(report)
            .replaceAll("<meta http-equiv=\"Content-Security-Policy\"[^>]*>", "");
    var script = new StringBuilder("window.__sent = [];\n");
    script.append("window.cefQuery = function(q) { window.__sent.push(q.request); };\n");
    script.append(addedScript);
    int end = html.lastIndexOf("</body>");
    assertThat(end).as(report + " has a body to inject into").isPositive();
    var name = report.getFileName();
    var page = Files.createTempDirectory(tmp, "page").resolve(name);
    Files.writeString(
        page, html.substring(0, end) + "<script>\n" + script + "</script>\n" + html.substring(end));

    var dom = page.resolveSibling("dom-" + name);
    var profile = Files.createTempDirectory(tmp, "chrome-profile");
    var process =
        new ProcessBuilder(
                chrome,
                "--headless",
                "--disable-gpu",
                "--no-sandbox",
                "--user-data-dir=" + profile,
                "--virtual-time-budget=3000",
                "--dump-dom",
                page.toUri() + fragment)
            .redirectOutput(dom.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Chrome did not finish in 60 s on " + report);
    }
    var dumped = Files.readString(dom);
    var matcher =
        Pattern.compile("(?s)<pre id=\"timeline-click-result\">(.*?)</pre>").matcher(dumped);
    assertThat(matcher.find())
        .as("Chrome (%s, exit %d) dumped no result for %s", chrome, process.exitValue(), report)
        .isTrue();
    var result = GSON.fromJson(unescape(matcher.group(1)), JsonObject.class);
    assertThat(result.has("error")).as("harness error: " + result.get("error")).isFalse();
    return result;
  }

  /** {@code --dump-dom} serialises the text node as HTML. */
  private static String unescape(String text) {
    return text.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&");
  }

  static String resource(String name) throws IOException {
    try (InputStream in = ReportInChrome.class.getClassLoader().getResourceAsStream(name)) {
      assertThat(in).as(name).isNotNull();
      return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  static Path galleryDir() {
    return path(GALLERY_PROPERTY);
  }

  static Path exampleReport() {
    return path(EXAMPLE_PROPERTY);
  }

  private static Path path(String property) {
    var value = System.getProperty(property);
    assertThat(value)
        .as("system property " + property + " (set by model/build.gradle.kts)")
        .isNotNull();
    return Paths.get(value);
  }

  /** The Chrome binary, or a skip without one (a failure on CI). */
  private static String chrome() {
    var found = findChrome();
    if (found == null) {
      var onCi = System.getenv("CI") != null;
      assertThat(onCi)
          .as("no Chrome found ($CHROME, google-chrome, chromium) and CI is set: the test must run")
          .isFalse();
      assumeTrue(false, "no Chrome found; set CHROME to run the Timeline click tests");
    }
    return found;
  }

  private static String findChrome() {
    var fromEnv = System.getenv("CHROME");
    if (fromEnv != null && !fromEnv.isBlank()) {
      return fromEnv;
    }
    var names = List.of("google-chrome", "google-chrome-stable", "chromium", "chromium-browser");
    var path = System.getenv("PATH");
    if (path == null) {
      return null;
    }
    for (var name : names) {
      for (var dir : path.split(java.io.File.pathSeparator)) {
        var candidate = Paths.get(dir, name);
        if (Files.isExecutable(candidate)) {
          return candidate.toString();
        }
      }
    }
    return null;
  }
}
