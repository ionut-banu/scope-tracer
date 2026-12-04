package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link CliText}: how the analyzer CLI shows paths and exceptions on stderr (#149). The table of
 * {@link #rows()} and the decoder are written so that the agent's escaping (#136) can reuse them.
 */
class CliTextTest {

  /** The criterion 9 message: control characters, then far more than the cut. */
  static final String HOSTILE = "a\nb\rc\u001b[31md" + "e".repeat(5000);

  /** {@link #HOSTILE} as a message part: escaped, then cut at 1,000 characters. */
  static final String HOSTILE_ESCAPED = "a\\nb\\rc\\u001b[31md" + "e".repeat(982) + "...";

  // --- escaping ---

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
    assertThat(CliText.escape(input)).isEqualTo(expected);
    assertThat(CliText.escape(input, CliText.MAX_PART)).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rows")
  void everyRowDecodesBackToItsInput(String name, String input, String expected) {
    assertThat(decode(CliText.escape(input))).isEqualTo(input);
  }

  @Test
  void noTwoRowsGiveTheSameOutput() {
    var outputs = new HashSet<String>();
    for (var row : rows()) outputs.add(CliText.escape((String) row.get()[1]));
    assertThat(outputs).hasSize(rows().size());
  }

  /** #257: a bound far below zero must not throw; escape never throws. */
  @Test
  void aNegativeBoundDoesNotThrow() {
    for (int max : new int[] {-1, -3, -4, -5, -1000, Integer.MIN_VALUE}) {
      assertThat(CliText.escape("abc", max)).as("max %s", max).isEqualTo("...");
      assertThat(CliText.escape("", max)).as("max %s", max).isEmpty();
    }
  }

  /** #257: {@code null} is the text {@code null}, whatever the bound. */
  @Test
  void nullEscapesToTheTextNull() {
    assertThat(CliText.escape(null)).isEqualTo("null");
    assertThat(CliText.escape(null, CliText.MAX_PART)).isEqualTo("null");
    assertThat(CliText.escape(null, -5)).isEqualTo("null");
  }

  @Test
  void tenThousandRandomStringsDecodeBackAndAreSafe() {
    var random = new Random(149);
    for (int n = 0; n < 10_000; n++) {
      String input = randomString(random);
      String escaped = CliText.escape(input);
      assertThat(decode(escaped)).as("round trip of %s", escaped).isEqualTo(input);
      assertSafe(escaped);
    }
  }

  /** The code points the random strings are drawn from. */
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

  /**
   * True when the rules of #149 escape {@code cp}: written here from the rules, not taken from
   * {@link CliText}, so that a test of the output does not trust the code that made it.
   */
  static boolean escapes(int cp) {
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
  static void assertSafe(String s) {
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
   * Test-only decoder of the escapes: a backslash followed by a backslash, {@code t}, {@code n},
   * {@code r}, {@code u} and four hex digits, or {@code u} and hex digits in braces.
   */
  static String decode(String s) {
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

  // --- cutting ---

  @Test
  void aThousandCharactersAreNotCut() {
    assertThat(CliText.escape("a".repeat(1000), 1000)).isEqualTo("a".repeat(1000));
  }

  @Test
  void oneMoreIsCutWithDots() {
    assertThat(CliText.escape("a".repeat(1001), 1000)).isEqualTo("a".repeat(1000) + "...");
  }

  @Test
  void aSurrogatePairThatFitsIsKept() {
    String s = "a".repeat(998) + cp(0x1F600);
    assertThat(CliText.escape(s, 1000)).isEqualTo(s).hasSize(1000);
  }

  @Test
  void aSurrogatePairIsNotSplit() {
    assertThat(CliText.escape("a".repeat(999) + cp(0x1F600), 1000))
        .isEqualTo("a".repeat(999) + "...");
  }

  @Test
  void anEscapeIsNotSplit() {
    assertThat(CliText.escape("a".repeat(995) + "\u001b", 1000)).isEqualTo("a".repeat(995) + "...");
  }

  @Test
  void aMillionCharactersGiveExactlyAThousandAndThree() {
    assertThat(CliText.escape("x".repeat(1_000_000), 1000)).hasSize(1003).endsWith("...");
  }

  @Test
  void withoutALimitNothingIsCut() {
    String s = "\n".repeat(2500) + "b".repeat(2500);
    assertThat(CliText.escape(s)).isEqualTo("\\n".repeat(2500) + "b".repeat(2500));
  }

  // --- reason and detail ---

  private static Stream<Arguments> reasons() {
    return Stream.of(
        Arguments.of("message", new IllegalStateException("boom"), "IllegalStateException: boom"),
        Arguments.of("empty message", new IOException(""), "IOException"),
        Arguments.of("blank message", new IOException("   "), "IOException"),
        Arguments.of(
            "message repeats the cause",
            new RuntimeException(new IOException("disk full")),
            "RuntimeException; caused by IOException: disk full"),
        Arguments.of(
            "message and cause",
            new UncheckedIOException("reading t.jfr", new IOException("disk full")),
            "UncheckedIOException: reading t.jfr; caused by IOException: disk full"),
        Arguments.of("null", null, "unknown error"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("reasons")
  void reasonGives(String name, Throwable t, String expected) {
    assertThat(CliText.reason(t)).isEqualTo(expected);
  }

  @Test
  void reasonOfAnAnonymousClassIsItsBinaryName() {
    var anonymous = new RuntimeException() {};
    assertThat(CliText.reason(anonymous))
        .isEqualTo(anonymous.getClass().getName())
        .startsWith(CliTextTest.class.getName() + "$");
  }

  private static Stream<Arguments> details() {
    return Stream.of(
        Arguments.of(
            "message",
            new IOException("Not a complete Chunk header"),
            "Not a complete Chunk header"),
        Arguments.of("no message", new IOException(), "IOException"),
        Arguments.of("blank message", new IOException("  "), "IOException"),
        Arguments.of(
            "message repeats the cause",
            new IOException(new EOFException("short")),
            "IOException; caused by EOFException: short"),
        Arguments.of(
            "message and cause",
            new UncheckedIOException("reading t.jfr", new IOException("disk full")),
            "reading t.jfr; caused by IOException: disk full"),
        Arguments.of("null", null, "unknown error"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("details")
  void detailGives(String name, Throwable t, String expected) {
    assertThat(CliText.detail(t)).isEqualTo(expected);
  }

  @Test
  void detailOfAnAnonymousClassWhoseMessageThrowsIsItsBinaryName() {
    var anonymous =
        new RuntimeException("hidden") {
          @Override
          public String getMessage() {
            throw new IllegalStateException("no message");
          }
        };
    assertThat(CliText.detail(anonymous))
        .isEqualTo(anonymous.getClass().getName())
        .startsWith(CliTextTest.class.getName() + "$");
  }

  /** {@link CliText#reason} and {@link CliText#detail}, for the criteria that cover both. */
  private static Stream<Arguments> both() {
    return Stream.of(
        Arguments.of("reason", (Function<Throwable, String>) CliText::reason),
        Arguments.of("detail", (Function<Throwable, String>) CliText::detail));
  }

  /**
   * The expected text for {@code method}: the first entry is {@code <Type>: <message>} through
   * {@code reason}, and the message alone through {@code detail}; {@code <Type>} alone for both
   * when the message is left out ({@code null}). Then {@code rest}.
   */
  private static String expect(String method, String firstType, String firstMessage, String rest) {
    String first =
        firstMessage == null
            ? firstType
            : method.equals("detail") ? firstMessage : firstType + ": " + firstMessage;
    return first + rest;
  }

  // --- depth and cycles ---

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void anElevenDeepChainShowsFourEntriesAndDots(
      String method, Function<Throwable, String> describe) {
    Throwable t = new IOException("root");
    for (int i = 0; i <= 9; i++) t = new RuntimeException("level " + i, t);
    assertThat(describe.apply(t))
        .isEqualTo(
            expect(
                method,
                "RuntimeException",
                "level 9",
                "; caused by RuntimeException: level 8; caused by RuntimeException: level 7;"
                    + " caused by RuntimeException: level 6; caused by ..."));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aFourDeepChainHasNoDots(String method, Function<Throwable, String> describe) {
    Throwable t = new IOException("root");
    for (int i = 0; i <= 2; i++) t = new RuntimeException("level " + i, t);
    assertThat(describe.apply(t))
        .isEqualTo(
            expect(
                method,
                "RuntimeException",
                "level 2",
                "; caused by RuntimeException: level 1; caused by RuntimeException: level 0;"
                    + " caused by IOException: root"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aCycleOfTwoShowsTwoEntries(String method, Function<Throwable, String> describe) {
    var a = new RuntimeException("a");
    var b = new RuntimeException("b");
    a.initCause(b);
    b.initCause(a);
    assertThat(describe.apply(a))
        .isEqualTo(expect(method, "RuntimeException", "a", "; caused by RuntimeException: b"));
  }

  static final class OwnCause extends RuntimeException {
    OwnCause() {
      super("self");
    }

    @Override
    public synchronized Throwable getCause() {
      return this;
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aThrowableThatIsItsOwnCauseShowsOnce(String method, Function<Throwable, String> describe) {
    assertThat(describe.apply(new OwnCause())).isEqualTo(expect(method, "OwnCause", "self", ""));
  }

  static final class EndlessCause extends RuntimeException {
    @Override
    public synchronized Throwable getCause() {
      return new EndlessCause();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aCauseMadeOnEveryCallStopsAtFour(String method, Function<Throwable, String> describe) {
    assertThat(describe.apply(new EndlessCause()))
        .isEqualTo(
            "EndlessCause; caused by EndlessCause; caused by EndlessCause; caused by EndlessCause;"
                + " caused by ...");
  }

  // --- hostile throwables ---

  static final class MessageThrows extends RuntimeException {
    private final Throwable thrown;

    MessageThrows(Throwable thrown, Throwable cause) {
      super("hidden", cause);
      this.thrown = thrown;
    }

    @Override
    public String getMessage() {
      if (thrown instanceof RuntimeException e) throw e;
      throw (Error) thrown;
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aMessageThatThrowsLeavesTheTypeAndTheChainGoesOn(
      String method, Function<Throwable, String> describe) {
    for (Throwable thrown : List.of(new IllegalStateException("x"), new StackOverflowError())) {
      var t = new MessageThrows(thrown, new IOException("disk full"));
      assertThat(describe.apply(t)).isEqualTo("MessageThrows; caused by IOException: disk full");
      var top = new RuntimeException("top", new MessageThrows(thrown, new EOFException("short")));
      assertThat(describe.apply(top))
          .isEqualTo(
              expect(
                  method,
                  "RuntimeException",
                  "top",
                  "; caused by MessageThrows; caused by EOFException: short"));
    }
  }

  static final class CauseThrows extends RuntimeException {
    CauseThrows(String message) {
      super(message, new IOException("never shown"));
    }

    @Override
    public synchronized Throwable getCause() {
      throw new IllegalStateException("no cause");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aCauseThatThrowsStopsTheChainAfterThatEntry(
      String method, Function<Throwable, String> describe) {
    assertThat(describe.apply(new CauseThrows("top")))
        .isEqualTo(expect(method, "CauseThrows", "top", ""));
    var top = new RuntimeException("outer", new CauseThrows("inner"));
    assertThat(describe.apply(top))
        .isEqualTo(expect(method, "RuntimeException", "outer", "; caused by CauseThrows: inner"));
  }

  static final class ToStringThrows extends IOException {
    ToStringThrows(String message) {
      super(message);
    }

    @Override
    public String toString() {
      throw new IllegalStateException("no toString");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aCauseWhoseToStringThrowsKeepsTheMessage(
      String method, Function<Throwable, String> describe) {
    var top = new RuntimeException("top", new ToStringThrows("inner"));
    assertThat(describe.apply(top))
        .isEqualTo(expect(method, "RuntimeException", "top", "; caused by ToStringThrows: inner"));
  }

  static final class Marker extends RuntimeException {
    Marker(String message, Throwable cause) {
      super(message, cause);
    }

    @Override
    public String toString() {
      return "MARKER";
    }

    @Override
    public String getLocalizedMessage() {
      return "MARKER";
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void toStringAndGetLocalizedMessageAreNeverShown(
      String method, Function<Throwable, String> describe) {
    var t = new Marker("top", new Marker("inner", null));
    assertThat(describe.apply(t))
        .isEqualTo(expect(method, "Marker", "top", "; caused by Marker: inner"))
        .doesNotContain("MARKER");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void aSuppressedExceptionNeverAppears(String method, Function<Throwable, String> describe) {
    var t = new IllegalStateException("boom");
    t.addSuppressed(new IOException("SUPPRESSED"));
    assertThat(describe.apply(t))
        .isEqualTo(expect(method, "IllegalStateException", "boom", ""))
        .doesNotContain("SUPPRESSED");
  }

  // --- bounded and escaped ---

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void fiveMillionCharacterMessagesStayBounded(
      String method, Function<Throwable, String> describe) {
    Throwable t = null;
    for (int i = 0; i < 5; i++) t = new RuntimeException(("m" + i).repeat(500_000), t);
    String described = describe.apply(t);
    assertThat(described.length()).isLessThanOrEqualTo(4200);
    assertThat(described).endsWith("; caused by ...").doesNotContain("\n");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("both")
  void eachMessageIsEscapedAndCut(String method, Function<Throwable, String> describe) {
    var t = new IllegalStateException(HOSTILE, new IOException(HOSTILE));
    String described = describe.apply(t);
    assertThat(described)
        .isEqualTo(
            expect(
                method,
                "IllegalStateException",
                HOSTILE_ESCAPED,
                "; caused by IOException: " + HOSTILE_ESCAPED));
    assertSafe(described);
  }

  @Test
  void stdoutPathKeepsAPathWithOnlyABackslashAsItIs() {
    for (var p : List.of("/a/b.html", "C:\\new\\x.html", "caf\u00e9", cp(0x1F600), "")) {
      assertThat(CliText.stdoutPath(p)).isEqualTo(p);
    }
  }

  @Test
  void stdoutPathEscapesTheWholePathWhenOneCodePointNeedsIt() {
    for (var bad :
        List.of("\n", "\r", "\t", "\u001b", "\u007f", "\u200e", "\u2028", cp(0xF0000), "\ud800")) {
      var p = "a\\b" + bad + "c";
      assertThat(CliText.stdoutPath(p)).isEqualTo(CliText.escape(p)).contains("a\\\\b");
    }
  }

  @Test
  void stdoutPathNeverCutsAndToleratesNull() {
    var longPath = "x".repeat(5_000) + "\n";
    assertThat(CliText.stdoutPath(longPath)).hasSize(5_002);
    assertThat(CliText.stdoutPath(null)).isEqualTo("null");
  }

  private static String cp(int codePoint) {
    return Character.toString(codePoint);
  }
}
