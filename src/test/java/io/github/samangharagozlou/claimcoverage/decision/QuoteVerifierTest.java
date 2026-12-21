package io.github.samangharagozlou.claimcoverage.decision;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class QuoteVerifierTest {
    private final QuoteVerifier verifier = new QuoteVerifier("""
            Article 5.2 - Damage occurring during racing, time trials, or
                         competitive driving events on closed circuits
            The driver said: \u201Cit was not a race\u201D.
            """);

    @Test
    void quoteAcrossAWrappedLineIsFound() {
        assertTrue(verifier.contains("time trials, or competitive driving events"));
    }

    @Test
    void typographicQuotesMatchPlainOnes() {
        assertTrue(verifier.contains("said: \"it was not a race\""));
    }

    @Test
    void changedWordsAreNotFound() {
        assertFalse(verifier.contains("time trials or competitive driving events")); // comma removed
        assertFalse(verifier.contains("racing, time trials, or competitive events"));
        assertFalse(verifier.contains("Article 5.3"));
    }

    @Test
    void emptyOrMissingQuoteIsNeverVerified() {
        assertFalse(verifier.contains(""));
        assertFalse(verifier.contains("   "));
        assertFalse(verifier.contains(null));
    }

    @Test
    void numbersInBothDecimalStyles() {
        assertTrue(QuoteVerifier.quoteStatesNumber("BAC of 0.9", new BigDecimal("0.9")));
        assertTrue(QuoteVerifier.quoteStatesNumber("0,9 promille", new BigDecimal("0.9")));
        assertTrue(QuoteVerifier.quoteStatesNumber("EUR 1,250.00", new BigDecimal("1250")));
        assertTrue(QuoteVerifier.quoteStatesNumber("EUR 1.250,00", new BigDecimal("1250")));
        assertTrue(QuoteVerifier.quoteStatesNumber("250 euros", new BigDecimal("250.00")));
        assertFalse(QuoteVerifier.quoteStatesNumber("EUR 1,250.00", new BigDecimal("1.25")));
        assertFalse(QuoteVerifier.quoteStatesNumber("BAC of 0.9", new BigDecimal("0.5")));
        assertFalse(QuoteVerifier.quoteStatesNumber("no number here", new BigDecimal("1")));
    }

    @Test
    void modelDecimalsAreStrict() {
        assertEquals(new BigDecimal("0.9"), QuoteVerifier.decimal("0.9"));
        assertEquals(new BigDecimal("0.9"), QuoteVerifier.decimal("0,9"));
        assertNull(QuoteVerifier.decimal(""));
        assertNull(QuoteVerifier.decimal("about 1"));
        assertNull(QuoteVerifier.decimal("-1"));
        assertNull(QuoteVerifier.decimal("1e3"));
    }
}
