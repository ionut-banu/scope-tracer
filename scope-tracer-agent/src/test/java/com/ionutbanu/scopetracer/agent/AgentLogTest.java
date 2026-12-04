package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import net.bytebuddy.ByteBuddy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The one formatter behind every {@code [scope-tracer] WARN} reason (issue #132): {@code Type:
 * message; caused by Type: message}, bounded, escaped, and never throwing.
 */
class AgentLogTest {

  private static String describe(Throwable t) {
    return AgentLog.describe(t);
  }

  /** A chain of {@code depth} entries: {@code level <depth-2>} ... {@code level 0}, then root. */
  private static Throwable chain(int depth) {
    Throwable t = new IOException("root");
    for (int i = 0; i < depth - 1; i++) {
      t = new RuntimeException("level " + i, t);
    }
    return t;
  }

  // --- criterion 4 ---

  @Test
  void typeAndMessageThenEachCauseJoinedByCausedBy() {
    var t = new IllegalStateException("outer", new IOException("middle", new Error("inner")));

    assertThat(describe(t))
        .isEqualTo(
            "IllegalStateException: outer; caused by IOException: middle; caused by Error: inner");
  }

  @Test
  void anAnonymousTypeIsShownByItsBinaryName() {
    var t = new RuntimeException() {};

    assertThat(describe(t)).isEqualTo(t.getClass().getName()).contains("$");
    var withMessage = new RuntimeException("boom") {};
    assertThat(describe(withMessage)).isEqualTo(withMessage.getClass().getName() + ": boom");
  }

  // --- criterion 5 ---

  @Test
  void aNullEmptyOrBlankMessageIsLeftOutWithItsColon() {
    assertThat(describe(new IOException())).isEqualTo("IOException");
    assertThat(describe(new IOException(""))).isEqualTo("IOException");
    assertThat(describe(new IOException("   "))).isEqualTo("IOException");
    assertThat(describe(new IOException(" \t\n"))).isEqualTo("IOException");
    assertThat(describe(new IOException("x", new IOException(" "))))
        .isEqualTo("IOException: x; caused by IOException");
  }

  @Test
  void nullGivesUnknownErrorAndDoesNotThrow() {
    assertThat(describe(null)).isEqualTo("unknown error");
  }

  // --- criterion 6 ---

  @Test
  void aMessageThatOnlyRepeatsTheCauseIsNotPrintedTwice() {
    assertThat(describe(new RuntimeException(new IOException("disk full"))))
        .isEqualTo("RuntimeException; caused by IOException: disk full");
    assertThat(describe(new UncheckedIOException("reading t.jfr", new IOException("disk full"))))
        .isEqualTo("UncheckedIOException: reading t.jfr; caused by IOException: disk full");
  }

  @Test
  void aCauseWhoseToStringThrowsKeepsTheMessage() {
    var cause =
        new IOException("disk full") {
          @Override
          public String toString() {
            throw new IllegalStateException("no toString");
          }
        };
    var t = new RuntimeException("java.io.IOException: disk full", cause);

    assertThat(describe(t))
        .isEqualTo(
            "RuntimeException: java.io.IOException: disk full; caused by "
                + cause.getClass().getName()
                + ": disk full");
  }

  // --- criterion 7 ---

  @Test
  void controlCharactersInAMessageAreEscaped() {
    String reason = describe(new RuntimeException("a\tb\r\nc\u001bd e\u0000f"));

    assertThat(reason)
        .isEqualTo("RuntimeException: a\\tb\\r\\nc\\u001bd\\u2028e\\u0000f")
        .doesNotContain("\n")
        .doesNotContain("\u001b");
  }

  /** #136 raised the bound from 300 to 1,000; this was {@code ...CutAt300CharactersEach}. */
  @Test
  void aTypeAndAMessageAreCutAt1000CharactersEach() {
    String reason = describe(new RuntimeException("x".repeat(1_000_000)));

    assertThat(reason).isEqualTo("RuntimeException: " + "x".repeat(1000) + "...");
    assertThat(describe(new RuntimeException("y".repeat(1000)))).endsWith("y".repeat(1000));
  }

  /** #136: four 1,000-character parts; this was {@code ...StaysUnder2500Characters}. */
  @Test
  void aHugeMessageOnEveryEntryStaysUnder4200Characters() {
    Throwable t = new RuntimeException("m".repeat(1_000_000));
    for (int i = 0; i < 10; i++) t = new RuntimeException("z".repeat(1_000_000), t);

    assertThat(describe(t).length()).isLessThanOrEqualTo(4_200);
  }

  /** #136 raised the bound from 300 to 1,000; this was {@code aLongTypeNameIsCutToo}. */
  @Test
  void aLongTypeNameIsCutAt1000Too() {
    class T extends RuntimeException {}
    // the name is short; the cut for types is the same code as for messages
    assertThat(AgentLog.escape("T".repeat(1400), AgentLog.MAX_PART))
        .isEqualTo("T".repeat(1000) + "...");
    assertThat(describe(new T())).isEqualTo("T");
  }

  @Test
  void aPathIsEscapedAndNeverCut() {
    String path = "/a/" + "d".repeat(500) + "\nb\u001b.jfr";

    assertThat(AgentLog.path(path)).isEqualTo("/a/" + "d".repeat(500) + "\\nb\\u001b.jfr");
  }

  /** #135: an INFO or DEBUG path stays pastable unless it holds something that is escaped. */
  @Test
  void aCopyablePathIsRawUnlessItHoldsAControlCharacter() {
    assertThat(AgentLog.copyablePath("/a/b c/\u00e9.jfr")).isEqualTo("/a/b c/\u00e9.jfr");
    assertThat(AgentLog.copyablePath("C:\\Users\\new\\x.jfr")).isEqualTo("C:\\Users\\new\\x.jfr");
    assertThat(AgentLog.copyablePath("/a/\nb.jfr")).isEqualTo("/a/\\nb.jfr");
    assertThat(AgentLog.copyablePath("C:\\x\u001b[31m.jfr")).isEqualTo("C:\\\\x\\u001b[31m.jfr");
    assertThat(AgentLog.copyablePath("/a/\ud800.jfr")).isEqualTo("/a/\\ud800.jfr");
    assertThat(AgentLog.copyablePath("/a/" + new String(Character.toChars(0xF0000)) + ".jfr"))
        .isEqualTo("/a/\\u{f0000}.jfr");
    assertThat(AgentLog.copyablePath("/a/" + "d".repeat(1500) + "\n"))
        .isEqualTo("/a/" + "d".repeat(1500) + "\\n");
  }

  // --- criterion 8 ---

  @Test
  void atMostFourEntriesThenAnEllipsis() {
    assertThat(describe(chain(11)))
        .isEqualTo(
            "RuntimeException: level 9; caused by RuntimeException: level 8; caused by"
                + " RuntimeException: level 7; caused by RuntimeException: level 6; caused by ...");
  }

  @Test
  void aFourDeepChainHasNoEllipsisAndFiveHasOne() {
    assertThat(describe(chain(4)))
        .isEqualTo(
            "RuntimeException: level 2; caused by RuntimeException: level 1; caused by"
                + " RuntimeException: level 0; caused by IOException: root");
    assertThat(describe(chain(5))).endsWith("; caused by ...");
  }

  // --- criterion 9 ---

  @Test
  void aCycleStopsAtTheFirstThrowableAlreadyPrinted() {
    var a = new IllegalStateException("a");
    var b = new IllegalArgumentException("b", a);
    a.initCause(b);

    assertThat(describe(a))
        .isEqualTo("IllegalStateException: a; caused by IllegalArgumentException: b");
  }

  @Test
  void aThrowableThatIsItsOwnCauseGivesOneEntry() {
    var self =
        new IllegalStateException("me") {
          @Override
          public synchronized Throwable getCause() {
            return this;
          }
        };

    assertThat(describe(self)).isEqualTo(self.getClass().getName() + ": me");
  }

  // --- criterion 10 ---

  @Test
  void aMessageThatThrowsLeavesTheTypeAndTheChainGoesOn() {
    var t =
        new IllegalStateException("x", new IOException("disk full")) {
          @Override
          public String getMessage() {
            throw new UnsupportedOperationException("no message");
          }
        };

    assertThat(describe(t))
        .isEqualTo(t.getClass().getName() + "; caused by IOException: disk full");
  }

  @Test
  void aCauseThatThrowsStopsTheChainAfterThatEntry() {
    var t =
        new IllegalStateException("top") {
          @Override
          public synchronized Throwable getCause() {
            throw new UnsupportedOperationException("no cause");
          }
        };

    assertThat(describe(t)).isEqualTo(t.getClass().getName() + ": top");
  }

  @Test
  void neverCallsToStringOrGetLocalizedMessageOnTheThrowable() {
    var t =
        new IllegalStateException("plain") {
          @Override
          public String toString() {
            throw new AssertionError("toString called");
          }

          @Override
          public String getLocalizedMessage() {
            throw new AssertionError("getLocalizedMessage called");
          }
        };

    assertThat(describe(t)).isEqualTo(t.getClass().getName() + ": plain");
  }

  @Test
  void throwsNothingForAnyErrorKind() {
    var t =
        new Error("x") {
          @Override
          public String getMessage() {
            throw new StackOverflowError();
          }

          @Override
          public synchronized Throwable getCause() {
            throw new OutOfMemoryError();
          }
        };

    assertThatCode(() -> describe(t)).doesNotThrowAnyException();
    assertThat(describe(t)).isEqualTo(t.getClass().getName());
  }

  // --- criterion 11 ---

  @Test
  void suppressedExceptionsAndStackTracesAreNotPrinted() {
    var t = new IOException("boom");
    t.addSuppressed(new IllegalStateException("suppressed one"));

    assertThat(describe(t))
        .isEqualTo("IOException: boom")
        .doesNotContain("suppressed")
        .doesNotContain("\tat ");
  }

  // --- criterion 15, line F, from the real entry point ---

  @Test
  void recordUnderARegularFileGivesOneEscapedWarningLine(@TempDir Path dir) throws Exception {
    Path file = Files.writeString(dir.resolve("a\nfile"), "x");
    Path target = file.resolve("x.jfr");
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      AgentRecording.startIfRequested(AgentConfig.parse("record=" + target));
    } finally {
      System.setErr(original);
    }
    List<String> lines = bytes.toString(StandardCharsets.UTF_8).lines().toList();

    assertThat(lines)
        .singleElement()
        .asString()
        .startsWith(
            "[scope-tracer] WARN not recording: cannot record to " + AgentLog.path(target) + ": ")
        .contains("a\\nfile")
        .doesNotContain("\u001b");
  }

  // --- #136: the same escaping as the analyzer's CliText ---

  /**
   * Copied from the analyzer's {@code CliTextTest.rows()} (#149), not shared: the agent may not
   * depend on the analyzer's test classes. The two tables must stay the same.
   */
  static List<Arguments> rows() {
    return List.of(
        Arguments.of("backslash", "a\\b", "a\\\\b"),
        Arguments.of("backslash then n", "\\n", "\\\\n"),
        Arguments.of("LF", "\n", "\\n"),
        Arguments.of("CR LF", "\r\n", "\\r\\n"),
        Arguments.of("tab", "\t", "\\t"),
        Arguments.of("NUL", "\0", "\\u0000"),
        Arguments.of("ESC [31m", "\u001b[31m", "\\u001b[31m"),
        Arguments.of("DEL", "\u007f", "\\u007f"),
        Arguments.of("NEL", "\u0085", "\\u0085"),
        Arguments.of("LINE SEPARATOR", "\u2028", "\\u2028"),
        Arguments.of("PARAGRAPH SEPARATOR", "\u2029", "\\u2029"),
        Arguments.of("ZERO WIDTH SPACE", "\u200b", "\\u200b"),
        Arguments.of("private use U+E000", "\ue000", "\\ue000"),
        Arguments.of("lone high surrogate", "\ud800", "\\ud800"),
        Arguments.of("lone low surrogate then x", "\udc00x", "\\udc00x"),
        Arguments.of("LANGUAGE TAG U+E0001", cp(0xE0001), "\\u{e0001}"),
        Arguments.of("private use U+F0000", cp(0xF0000), "\\u{f0000}"),
        Arguments.of("U+10FFFF", cp(0x10FFFF), "\\u{10ffff}"),
        Arguments.of("the text of an escape", "\\u{e0001}", "\\\\u{e0001}"),
        // a noncharacter: unassigned, so escaped, and with four digits as it is not above U+FFFF
        Arguments.of("U+FFFF", "\uffff", "\\uffff"),
        // the first supplementary code point is assigned (LINEAR B SYLLABLE B008 A), so kept
        Arguments.of("U+10000", cp(0x10000), cp(0x10000)),
        Arguments.of("U+1F600", cp(0x1F600), cp(0x1F600)),
        Arguments.of("a real U+FFFD", "\ufffd", "\ufffd"),
        Arguments.of("e acute", "\u00e9", "\u00e9"),
        Arguments.of("CJK", "\u65e5\u672c", "\u65e5\u672c"),
        Arguments.of("Windows path", "C:\\Users\\me\\x.jfr", "C:\\\\Users\\\\me\\\\x.jfr"),
        Arguments.of("empty", "", ""));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rows")
  void escapeGivesExactlyTheRow(String name, String input, String expected) {
    assertThat(AgentLog.escape(input, Integer.MAX_VALUE)).isEqualTo(expected);
    assertThat(AgentLog.escape(input, AgentLog.MAX_PART)).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rows")
  void everyRowDecodesBackToItsInputAndIsSafe(String name, String input, String expected) {
    String escaped = AgentLog.escape(input, Integer.MAX_VALUE);
    assertThat(decode(escaped)).isEqualTo(input);
    assertSafe(escaped);
  }

  @Test
  void noTwoRowsGiveTheSameOutput() {
    var outputs = new HashSet<String>();
    for (var row : rows()) outputs.add(AgentLog.escape((String) row.get()[1], Integer.MAX_VALUE));
    assertThat(outputs).hasSize(rows().size());
  }

  @Test
  void tenThousandRandomStringsDecodeBackAndAreSafe() {
    var random = new Random(136);
    for (int n = 0; n < 10_000; n++) {
      String input = randomString(random);
      String escaped = AgentLog.escape(input, Integer.MAX_VALUE);
      assertThat(decode(escaped)).as("round trip of %s", escaped).isEqualTo(input);
      assertSafe(escaped);
      String cut = AgentLog.escape(input, 20);
      assertThat(cut.endsWith("...") ? cut.length() - 3 : cut.length()).isLessThanOrEqualTo(20);
    }
  }

  /** #257: the round trip over every code point, not only the pool the other test draws from. */
  @Test
  void tenThousandStringsFromAllCodePointsDecodeBackAndAreSafe() {
    var random = new Random(257);
    for (int n = 0; n < 10_000; n++) {
      var sb = new StringBuilder();
      int length = random.nextInt(51);
      for (int i = 0; i < length; i++)
        sb.appendCodePoint(random.nextInt(Character.MAX_CODE_POINT + 1));
      String input = sb.toString();
      String escaped = AgentLog.escape(input, Integer.MAX_VALUE);
      assertThat(decode(escaped)).as("round trip of %s", escaped).isEqualTo(input);
      assertSafe(escaped);
    }
  }

  /** #257: a bound far below zero must not throw; escape never throws. */
  @Test
  void aNegativeBoundDoesNotThrow() {
    for (int max : new int[] {-1, -3, -4, -5, -1000, Integer.MIN_VALUE}) {
      assertThat(AgentLog.escape("abc", max)).as("max %s", max).isEqualTo("...");
      assertThat(AgentLog.escape("", max)).as("max %s", max).isEmpty();
    }
  }

  /** #257: {@code null} is the text {@code null}, whatever the bound. */
  @Test
  void nullEscapesToTheTextNull() {
    assertThat(AgentLog.escape(null, Integer.MAX_VALUE)).isEqualTo("null");
    assertThat(AgentLog.escape(null, AgentLog.MAX_PART)).isEqualTo("null");
    assertThat(AgentLog.escape(null, -5)).isEqualTo("null");
  }

  /** #257: a type name over 1,000 characters, made by ByteBuddy, goes through {@code describe}. */
  @Test
  void aTypeNameOver1000CharactersIsCutThroughDescribe() throws Exception {
    String simple = "T".repeat(1400);
    Class<?> type =
        new ByteBuddy()
            .subclass(RuntimeException.class)
            .name("generated." + simple)
            .make()
            .load(getClass().getClassLoader())
            .getLoaded();
    var t = (Throwable) type.getDeclaredConstructor().newInstance();

    assertThat(type.getSimpleName()).hasSize(1400);
    assertThat(describe(t)).isEqualTo("T".repeat(1000) + "...");
  }

  /** The code points the random strings are drawn from, as in {@code CliTextTest}. */
  private static final int[] POOL = pool();

  private static int[] pool() {
    var pool = new ArrayList<Integer>();
    for (char c = 'a'; c <= 'z'; c++) pool.add((int) c);
    for (char c = 'A'; c <= 'Z'; c++) pool.add((int) c);
    for (char c : "\\u{}0123456789abcdefABCDEF".toCharArray()) pool.add((int) c);
    for (int c = 0; c <= 0x1F; c++) pool.add(c);
    for (int c = 0x7F; c <= 0x9F; c++) pool.add(c);
    pool.add(0x2028);
    pool.add(0x2029);
    pool.add(0xFFFD);
    // unpaired surrogates, alone; two in a row may happen to make a pair
    pool.add(0xD800);
    pool.add(0xDBFF);
    pool.add(0xDC00);
    pool.add(0xDFFF);
    // paired: printable and non-printable supplementary code points
    pool.add(0x1F600);
    pool.add(0x20000);
    pool.add(0x10000);
    pool.add(0xE0001);
    pool.add(0xF0000);
    pool.add(0x10FFFF);
    return pool.stream().mapToInt(Integer::intValue).toArray();
  }

  private static String randomString(Random random) {
    var sb = new StringBuilder();
    int length = random.nextInt(51);
    for (int i = 0; i < length; i++) sb.appendCodePoint(POOL[random.nextInt(POOL.length)]);
    return sb.toString();
  }

  /** Any code point at all, lone surrogates included: for the no-throw test. */
  private static String anyCodePoints(Random random) {
    var sb = new StringBuilder();
    int length = random.nextInt(51);
    for (int i = 0; i < length; i++) {
      sb.appendCodePoint(random.nextInt(Character.MAX_CODE_POINT + 1));
    }
    return sb.toString();
  }

  /**
   * True when the rules of #136 escape {@code cp}: written here from the rules, not taken from
   * {@link AgentLog}, so that a test of the output does not trust the code that made it.
   */
  private static boolean escapes(int cp) {
    if (cp == '\\' || Character.isISOControl(cp)) return true;
    int type = Character.getType(cp);
    return type == Character.FORMAT
        || type == Character.UNASSIGNED
        || type == Character.SURROGATE
        || type == Character.LINE_SEPARATOR
        || type == Character.PARAGRAPH_SEPARATOR
        || type == Character.PRIVATE_USE;
  }

  /** {@code s} holds no code point that would be escaped other than a backslash. */
  private static void assertSafe(String s) {
    for (int i = 0; i < s.length(); ) {
      int cp = s.codePointAt(i);
      if (cp != '\\') {
        assertThat(escapes(cp)).as("U+%04X at %d in %s", cp, i, s).isFalse();
      }
      assertThat(Character.isSurrogate((char) cp) && Character.charCount(cp) == 1)
          .as("an unpaired surrogate at %d", i)
          .isFalse();
      i += Character.charCount(cp);
    }
  }

  /**
   * Test-only decoder, copied from {@code CliTextTest}: a backslash followed by a backslash, {@code
   * t}, {@code n}, {@code r}, {@code u} and four hex digits, or {@code u} and hex digits in braces.
   * Any other backslash fails the test.
   */
  private static String decode(String s) {
    var sb = new StringBuilder();
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c != '\\') {
        sb.append(c);
        i++;
        continue;
      }
      char next = s.charAt(i + 1);
      switch (next) {
        case '\\' -> {
          sb.append('\\');
          i += 2;
        }
        case 't' -> {
          sb.append('\t');
          i += 2;
        }
        case 'n' -> {
          sb.append('\n');
          i += 2;
        }
        case 'r' -> {
          sb.append('\r');
          i += 2;
        }
        case 'u' -> {
          if (s.charAt(i + 2) == '{') {
            int close = s.indexOf('}', i + 3);
            sb.appendCodePoint(Integer.parseInt(s.substring(i + 3, close), 16));
            i = close + 1;
          } else {
            sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
            i += 6;
          }
        }
        default -> throw new AssertionError("not an escape at " + i + " in " + s);
      }
    }
    return sb.toString();
  }

  // --- #136: the cut at 1,000 ---

  @Test
  void maxPartIsAThousand() {
    assertThat(AgentLog.MAX_PART).isEqualTo(1000);
  }

  @Test
  void aThousandCharactersAreNotCut() {
    assertThat(AgentLog.escape("a".repeat(1000), AgentLog.MAX_PART)).isEqualTo("a".repeat(1000));
  }

  @Test
  void oneMoreIsCutWithDots() {
    assertThat(AgentLog.escape("a".repeat(1001), AgentLog.MAX_PART))
        .isEqualTo("a".repeat(1000) + "...");
  }

  @Test
  void aSurrogatePairThatFitsIsKept() {
    String s = "a".repeat(998) + cp(0x1F600);
    assertThat(AgentLog.escape(s, AgentLog.MAX_PART)).isEqualTo(s).hasSize(1000);
  }

  @Test
  void aSurrogatePairIsNotSplit() {
    assertThat(AgentLog.escape("a".repeat(999) + cp(0x1F600), AgentLog.MAX_PART))
        .isEqualTo("a".repeat(999) + "...");
  }

  @Test
  void anEscapeIsNotSplit() {
    assertThat(AgentLog.escape("a".repeat(995) + "\u001b", AgentLog.MAX_PART))
        .isEqualTo("a".repeat(995) + "...");
  }

  @Test
  void aMillionCharactersGiveExactlyAThousandAndThree() {
    assertThat(AgentLog.escape("x".repeat(1_000_000), AgentLog.MAX_PART))
        .hasSize(1003)
        .endsWith("...");
  }

  @Test
  void thePartBeforeTheDotsIsNeverLongerThanTheBound() {
    var inputs = new ArrayList<String>();
    for (var row : rows()) inputs.add(((String) row.get()[1]).repeat(400));
    inputs.add("a".repeat(1001));
    inputs.add("a".repeat(999) + cp(0x1F600));
    inputs.add("a".repeat(995) + "\u001b");
    inputs.add("a".repeat(999) + "\\");
    inputs.add("a".repeat(995) + cp(0xE0001));
    inputs.add("x".repeat(1_000_000));
    for (String input : inputs) {
      String cut = AgentLog.escape(input, AgentLog.MAX_PART);
      String kept = cut.endsWith("...") ? cut.substring(0, cut.length() - 3) : cut;
      assertThat(kept.length()).as("kept part of %s", cut).isLessThanOrEqualTo(AgentLog.MAX_PART);
      assertSafe(kept);
      decode(kept);
    }
  }

  // --- #136: a reason and a path ---

  @Test
  void aBackslashAndASupplementaryCodePointInAReasonAreEscaped() {
    var t = new RuntimeException("C:\\dir\\x.jfr", new IOException("\uDB40\uDC01"));

    assertThat(describe(t))
        .isEqualTo("RuntimeException: C:\\\\dir\\\\x.jfr; caused by IOException: \\u{e0001}");
  }

  @Test
  void a1200CharacterMessageIsCutAt1000() {
    assertThat(describe(new RuntimeException("q".repeat(1200))))
        .isEqualTo("RuntimeException: " + "q".repeat(1000) + "...");
  }

  @Test
  void fiveMillionCharacterMessagesGiveAtMost4200Characters() {
    Throwable t = null;
    for (int i = 0; i < 5; i++) t = new RuntimeException(("m" + i).repeat(500_000), t);

    assertThat(describe(t)).endsWith("; caused by ...").doesNotContain("\n");
    assertThat(describe(t).length()).isLessThanOrEqualTo(4_200);
  }

  @Test
  void aLongPathWithABackslashIsEscapedAndNotCut() {
    String path = "/a/" + "d".repeat(1500) + "\\b\n.jfr";

    assertThat(AgentLog.path(path)).isEqualTo("/a/" + "d".repeat(1500) + "\\\\b\\n.jfr");
  }

  // --- #136: never throws ---

  @Test
  void escapeNeverThrowsOnHostileOrRandomInput() {
    String[] badValues = {
      "",
      "\0",
      "NaN",
      "-NaN",
      "Infinity",
      "-Infinity",
      "1e999",
      "-1e999",
      "abc",
      "-1",
      "0",
      "99999999999999999999",
      "\t\r\n",
      "[",
      "***",
      "9".repeat(1_000_000),
      "x".repeat(1_000_000),
      "true",
      "false",
      "\ud800",
      null
    };
    for (String bad : badValues) {
      for (int max : new int[] {0, 1, 3, 100, AgentLog.MAX_PART, Integer.MAX_VALUE}) {
        assertThatCode(() -> AgentLog.escape(bad, max)).doesNotThrowAnyException();
      }
    }
    var random = new Random(1360);
    for (int n = 0; n < 10_000; n++) {
      String input = anyCodePoints(random);
      assertThatCode(() -> AgentLog.escape(input, AgentLog.MAX_PART)).doesNotThrowAnyException();
      assertThatCode(() -> AgentLog.escape(input, 7)).doesNotThrowAnyException();
    }
  }

  private static String cp(int codePoint) {
    return Character.toString(codePoint);
  }
}
