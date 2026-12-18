package io.github.samangharagozlou.claimcoverage;

import org.springframework.http.HttpStatus;

/** Never propagate claim text, provider bodies, HTTP headers or parser exceptions. */
final class ReviewFailure extends RuntimeException {
    private final HttpStatus status;

    private ReviewFailure(HttpStatus status, String message) {
        super(message, null, false, false);
        this.status = status;
    }

    HttpStatus status() {
        return status;
    }

    static ReviewFailure blocked() {
        return new ReviewFailure(HttpStatus.FORBIDDEN, "Claim not approved for external review.");
    }

    static ReviewFailure oversized() {
        return new ReviewFailure(HttpStatus.CONTENT_TOO_LARGE, "Claim exceeds review limits.");
    }

    static ReviewFailure invalid() {
        return new ReviewFailure(HttpStatus.BAD_GATEWAY, "Invalid claim review response.");
    }

    static ReviewFailure rejected() {
        return new ReviewFailure(HttpStatus.BAD_GATEWAY, "Claim review provider rejected the request.");
    }

    static ReviewFailure unavailable() {
        return new ReviewFailure(HttpStatus.SERVICE_UNAVAILABLE, "Claim review temporarily unavailable.");
    }
}
