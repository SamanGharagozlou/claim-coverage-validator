package io.github.samangharagozlou.claimcoverage.llm;

import java.util.List;

/**
 * Result of the adversarial payout check: for each exclusion, the strongest honest argument
 * that it applies. A different prompt from the analysis, so its errors are less correlated.
 */
public record Challenge(List<Item> challenges) {

    public Challenge {
        challenges = List.copyOf(challenges);
    }

    public enum Strength { STRONG, WEAK, NONE }

    /** Argument comes before strength in the schema: the model argues first, then rates. */
    public record Item(String article, String argument, String policyQuote, String claimQuote, Strength strength) {}
}
