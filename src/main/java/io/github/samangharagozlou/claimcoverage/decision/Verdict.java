package io.github.samangharagozlou.claimcoverage.decision;

import java.math.BigDecimal;
import java.util.List;

/**
 * The /validate response. Every field is computed by code from verified model findings.
 * Serialised in snake_case by the API layer.
 */
public record Verdict(
        Decision decision,
        List<Clause> applicableCoverage,
        List<Clause> applicableExclusions,
        Money deductible,
        List<Evidence> evidence,
        Confidence confidence,
        List<String> notes,
        boolean requiresReview,
        Trace trace) {

    public Verdict {
        applicableCoverage = List.copyOf(applicableCoverage);
        applicableExclusions = List.copyOf(applicableExclusions);
        evidence = List.copyOf(evidence);
        notes = List.copyOf(notes);
    }

    public enum Decision { COVERED, NOT_COVERED, PARTIAL, UNCERTAIN }

    /** HIGH only when every check passed and nothing was unclear. Never the model's own opinion. */
    public enum Confidence { HIGH, LOW }

    public enum Source { POLICY, CLAIM }

    /** A policy clause and why it is listed. status is APPLIES or UNCLEAR for exclusions. */
    public record Clause(String article, String status, String reason) {}

    public record Money(BigDecimal amount, String currency) {}

    /** An exact quote that was verified to exist in the named document. */
    public record Evidence(Source source, String documentId, String article, String quote) {}

    /** What produced this verdict, for audit and debugging. Contains no document text. */
    public record Trace(String model, String promptVersion, int modelRuns, boolean runsAgreed) {}
}
