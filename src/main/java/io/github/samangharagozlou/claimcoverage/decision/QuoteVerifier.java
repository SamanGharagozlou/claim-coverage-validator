package io.github.samangharagozlou.claimcoverage.decision;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Checks that model quotes really exist in a document, and that numbers the model reports
 * really appear in the quote it gives. Whitespace is normalised because documents wrap lines;
 * everything else must match exactly. This is verification, not interpretation.
 */
public final class QuoteVerifier {
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");

    private final String document;

    public QuoteVerifier(String document) {
        this.document = normalise(document);
    }

    static String normalise(String text) {
        // Typographic quotes and dashes are common copy differences; treat them as their ASCII forms.
        String plain = text.replace('\u2018', '\'').replace('\u2019', '\'')
                .replace('\u201C', '"').replace('\u201D', '"')
                .replace('\u2013', '-').replace('\u2014', '-').replace('\u00A0', ' ');
        return SPACE.matcher(plain).replaceAll(" ").strip();
    }

    /** True if the quote is non-empty and appears in the document. */
    public boolean contains(String quote) {
        if (quote == null) return false;
        String needle = normalise(quote);
        return !needle.isEmpty() && document.contains(needle);
    }

    /** Parses a plain decimal the model wrote, accepting a comma as decimal mark. Null if invalid. */
    public static BigDecimal decimal(String value) {
        if (value == null) return null;
        String text = value.strip().replace(',', '.');
        if (!text.matches("\\d+(\\.\\d+)?")) return null;
        return new BigDecimal(text);
    }

    /**
     * True if the quote contains a number equal to the value. Accepts "0.9", "0,9",
     * "250", "250.00", "1,250.00" and "1.250,00" style numbers.
     */
    public static boolean quoteStatesNumber(String quote, BigDecimal value) {
        if (quote == null || value == null) return false;
        var matcher = NUMBER.matcher(quote);
        while (matcher.find()) {
            for (BigDecimal candidate : readings(matcher.group())) {
                if (candidate.compareTo(value) == 0) return true;
            }
        }
        return false;
    }

    /** All sensible readings of a number token, for both decimal conventions. */
    private static BigDecimal[] readings(String token) {
        int dot = token.lastIndexOf('.'), comma = token.lastIndexOf(',');
        if (dot >= 0 && comma >= 0) {
            // Both marks present: the last one is the decimal mark. 1,250.00 and 1.250,00 -> 1250.00
            char decimal = dot > comma ? '.' : ',';
            char thousands = decimal == '.' ? ',' : '.';
            return new BigDecimal[]{parse(token.replace(String.valueOf(thousands), "").replace(decimal, '.'))};
        }
        if (dot < 0 && comma < 0) return new BigDecimal[]{parse(token)};
        // One kind of mark: it may be a decimal mark (0,9 / 250.00) or a thousands mark (1,250 / 1.250).
        char mark = dot >= 0 ? '.' : ',';
        return new BigDecimal[]{parse(token.replace(mark, '.')), parse(token.replace(String.valueOf(mark), ""))};
    }

    private static BigDecimal parse(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return BigDecimal.valueOf(Long.MIN_VALUE);
        }
    }
}
