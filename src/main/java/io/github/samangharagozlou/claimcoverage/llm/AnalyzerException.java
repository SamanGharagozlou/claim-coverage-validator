package io.github.samangharagozlou.claimcoverage.llm;

/** Carries no document text, provider body or headers, so it is safe to log and return. */
public final class AnalyzerException extends RuntimeException {

    public enum Kind {
        /** Timeout, rate limit or provider outage. The API returns 503. */
        UNAVAILABLE,
        /** Output does not match the schema. The caller retries once, then returns UNCERTAIN. */
        INVALID,
        /** The provider refused the request, for example a bad key. The API returns 502. */
        REJECTED,
        /** The documents are too large to send. The API returns 413. */
        OVERSIZED
    }

    private final Kind kind;

    public AnalyzerException(Kind kind, String message) {
        super(message, null, false, false);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
