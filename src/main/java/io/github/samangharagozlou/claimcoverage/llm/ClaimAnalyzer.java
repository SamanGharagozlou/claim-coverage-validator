package io.github.samangharagozlou.claimcoverage.llm;

/**
 * The only boundary to the language model. Implementations read the two documents and
 * report clause-by-clause findings with exact quotes. They never decide coverage.
 */
@FunctionalInterface
public interface ClaimAnalyzer {

    /**
     * @throws AnalyzerException UNAVAILABLE for timeouts and provider outages,
     *                           INVALID for output that does not match the schema,
     *                           REJECTED for a request the provider refuses (bad key, bad request).
     */
    ClaimAnalysis analyze(String policyText, String claimText);
}
