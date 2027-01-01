package com.ionutbanu.scopetracer.analyzer;

/**
 * Text in the run view's drawings: how wide it is taken to be, cutting it to a width, and making it
 * safe to write. A browser's own metrics are not known here, so a character is taken to be 0.6 of
 * the font size wide, as in a monospace font, and a wide one twice that.
 */
final class SvgText {

  private SvgText() {}

  /**
   * The code points a monospace font gives two cells, besides the emoji: pairs of first and last,
   * following Unicode's East Asian Width, with whole blocks where that only counts too much.
   */
  private static final int[] WIDE = {
    0x1100, 0x11FF, // Hangul jamo
    0x2329, 0x232A, // angle brackets
    0x2630, 0x2637, // trigrams
    0x268A, 0x268F, // monograms and digrams
    0x2E80, 0xA4CF, // CJK radicals and punctuation, kana, Bopomofo, Han, Yi
    0xA960, 0xA97F, // Hangul jamo extended-A
    0xAC00, 0xD7FF, // Hangul syllables and jamo extended-B
    0xF900, 0xFAFF, // CJK compatibility ideographs
    0xFE10, 0xFE6F, // vertical, compatibility and small forms
    0xFF00, 0xFFEF, // half-width and fullwidth forms
    0x16FE0, 0x18DFF, // Tangut and Khitan
    0x1AFF0, 0x1B2FF, // kana supplements and Nushu
    0x1D300, 0x1D37F, // Tai Xuan Jing symbols and counting rods
    0x1F200, 0x1F2FF, // enclosed ideographic supplement
    0x20000, 0x3FFFD // the supplementary and tertiary ideographic planes
  };

  static double width(String text, double font) {
    return 0.6 * font * cells(text);
  }

  /** How many characters' widths {@code text} takes. */
  private static int cells(String text) {
    return text.codePoints().map(SvgText::cells).sum();
  }

  /**
   * 2 for a wide code point, 1 for any other, a combining mark or a joiner among them, which only
   * overestimates. No ASCII is wide, though {@code #} and the digits are emoji to Unicode.
   */
  private static int cells(int c) {
    if (c >= 0x80 && Character.isEmoji(c)) return 2;
    for (int i = 0; i < WIDE.length; i += 2) {
      if (c >= WIDE[i] && c <= WIDE[i + 1]) return 2;
    }
    return 1;
  }

  static int characters(int width, double font) {
    return (int) (width / (0.6 * font));
  }

  /** {@code text}, or as much of it as {@code max} characters' widths hold with a {@code …}. */
  static String cut(String text, int max) {
    if (cells(text) <= max) return text;
    int end = 0;
    int used = 0;
    while (end < text.length()) {
      int c = text.codePointAt(end);
      used += cells(c);
      if (used > max - 1) break;
      end += Character.charCount(c);
    }
    return text.substring(0, end) + "…";
  }

  static String escape(String text) {
    return ReportFormat.escape(clean(text));
  }

  /** {@code text} with what XML does not allow, a lone surrogate among it, replaced. */
  static String clean(String text) {
    var out = new StringBuilder(text.length());
    text.codePoints()
        .map(
            c -> {
              boolean allowed =
                  c == '\t'
                      || c == '\n'
                      || c == '\r'
                      || c >= 0x20 && c < 0xD800
                      || c >= 0xE000 && c != 0xFFFE && c != 0xFFFF;
              return allowed ? c : 0xFFFD;
            })
        .forEach(out::appendCodePoint);
    return out.toString();
  }

  /**
   * {@code text} with each lone surrogate, which UTF-8 cannot hold, replaced by U+FFFD (#435);
   * everything else is kept, what {@link #clean} replaces included.
   */
  static String wellFormed(String text) {
    // A pair is one code point, so a code point in the surrogate range has no other half
    if (text.codePoints().noneMatch(SvgText::isSurrogate)) return text;
    var out = new StringBuilder(text.length());
    text.codePoints().map(c -> isSurrogate(c) ? 0xFFFD : c).forEach(out::appendCodePoint);
    return out.toString();
  }

  private static boolean isSurrogate(int c) {
    return c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE;
  }

  /**
   * Appends a {@code <text>}, whose size and anchor the drawing's stylesheet gives by {@code css};
   * {@code text} is unescaped.
   */
  static void write(StringBuilder sb, String css, int x, int y, String text) {
    sb.append("<text class=\"")
        .append(css)
        .append("\" x=\"")
        .append(x)
        .append("\" y=\"")
        .append(y)
        .append("\">")
        .append(escape(text))
        .append("</text>");
  }
}
