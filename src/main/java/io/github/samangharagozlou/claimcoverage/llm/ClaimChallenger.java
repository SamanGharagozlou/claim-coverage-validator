package io.github.samangharagozlou.claimcoverage.llm;

/**
 * Adversarial check run before any payout: looks for the strongest reason an exclusion might
 * apply. Throws {@link AnalyzerException} with the same kinds as {@link ClaimAnalyzer}.
 */
@FunctionalInterface
public interface ClaimChallenger {
    Challenge challenge(String policyText, String claimText);
}
