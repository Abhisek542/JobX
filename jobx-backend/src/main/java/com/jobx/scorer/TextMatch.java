package com.jobx.scorer;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Whole-word / whole-phrase matching shared by keywords, exclude words and
 * aliases. Compiled once per term, never per lookup (audit P1: a profile
 * save used to compile up to 100 regexes per job).
 *
 * Two rules carried over from v1, both learned the hard way:
 *  - a boundary is asserted only on a side where the term ends in a word
 *    character, because "\bc++\b" can never match anything. So "c++", "c#"
 *    and ".net" work, and ".net" also matches "asp.net".
 *  - matching is whole-word, never substring: "java" does not hit
 *    "javascript", and "lead" does not hit "leading".
 *
 * New in v2 (audit P3): a "word character" is any Unicode letter, combining
 * mark or digit, plus '_'. The ASCII-only class let a non-ASCII keyword
 * match inside a longer word ("café" in "cafés"). Lower-casing always uses
 * Locale.ROOT, so a JVM running in a Turkish locale still maps "I" to "i".
 *
 * landing-scorer.ts mirrors this file. The two are pinned together by
 * shared/scoring-vectors.json.
 */
public final class TextMatch {

    private static final String WORD_CLASS = "[\\p{L}\\p{M}\\p{N}_]";

    private TextMatch() {
    }

    /** Lower-cases the way every matcher in the scorer does. */
    public static String lower(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }

    /** True for the characters {@link #WORD_CLASS} matches. */
    static boolean isWordChar(int codePoint) {
        return Character.isLetterOrDigit(codePoint)
                || codePoint == '_'
                || Character.getType(codePoint) == Character.NON_SPACING_MARK
                || Character.getType(codePoint) == Character.COMBINING_SPACING_MARK
                || Character.getType(codePoint) == Character.ENCLOSING_MARK;
    }

    /**
     * Compiles a term for {@link Pattern#matcher}.find() against text already
     * passed through {@link #lower}. Null for a blank term, which never matches.
     */
    public static Pattern compile(String term) {
        if (term == null || term.isBlank()) return null;
        String t = lower(term.trim());
        int first = t.codePointAt(0);
        int last = t.codePointBefore(t.length());
        String pattern = (isWordChar(first) ? "(?<!" + WORD_CLASS + ")" : "")
                + Pattern.quote(t)
                + (isWordChar(last) ? "(?!" + WORD_CLASS + ")" : "");
        return Pattern.compile(pattern);
    }

    /** One-off convenience. Callers that loop should keep the compiled Pattern. */
    public static boolean containsWord(String textLc, String term) {
        Pattern p = compile(term);
        return p != null && p.matcher(textLc).find();
    }
}
