package io.github.samangharagozlou.claimcoverage.decision;

/** The claim names a different policy. The API returns 422. */
public final class PolicyMismatchException extends RuntimeException {
    public PolicyMismatchException() {
        super("The claim refers to a different policy number.", null, false, false);
    }
}
