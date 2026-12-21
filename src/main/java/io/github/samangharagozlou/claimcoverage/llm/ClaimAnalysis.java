package io.github.samangharagozlou.claimcoverage.llm;

import java.util.List;
import java.util.Objects;

/**
 * What the model returns for one (policy, claim) pair. The model only reads and reports.
 * It never decides coverage: code verifies every quote and makes the decision.
 *
 * <p>Empty strings mean "not stated". The schema avoids JSON null on purpose, so the
 * model always fills every field and absence is explicit.
 */
public record ClaimAnalysis(
        PolicyFacts policy,
        ClaimFacts claim,
        List<ClauseAssessment> coverages,
        List<ClauseAssessment> exclusions,
        List<ThresholdCheck> thresholds,
        Waiver waiver,
        List<LossItem> lossItems) {

    public ClaimAnalysis {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(waiver, "waiver");
        // List.copyOf rejects null lists and null elements, and makes the lists immutable.
        coverages = List.copyOf(coverages);
        exclusions = List.copyOf(exclusions);
        thresholds = List.copyOf(thresholds);
        lossItems = List.copyOf(lossItems);
    }

    /** Model judgement for one clause. */
    public enum Status { APPLIES, DOES_NOT_APPLY, UNCLEAR }

    /** A fact that may be stated, denied, or unknown. */
    public enum Answer { YES, NO, UNKNOWN }

    /** Whose measurement a number belongs to. */
    public enum Subject { POLICYHOLDER, OTHER_PERSON, UNKNOWN }

    /** Comparison written in the policy, for example "BAC > 0.5" is GT. */
    public enum Operator { GT, GTE, LT, LTE }

    public enum LossStatus { COVERED, EXCLUDED, UNCLEAR }

    public record Quoted(String value, String quote) {}

    public record Period(String start, String end, String quote) {}

    public record Deductible(String amount, String currency, String quote) {}

    public record PolicyFacts(Quoted policyNumber, Period period, Deductible deductible, String waiverCondition) {}

    public record ClaimFacts(Quoted policyNumber, Quoted incidentDate) {}

    /** Reason comes before status in the schema: the model explains first, then decides. */
    public record ClauseAssessment(String article, String reason, Status status,
                                   String policyQuote, String claimQuote) {}

    /**
     * A numeric condition from the policy, such as a blood alcohol limit. The model only
     * reports the numbers and quotes. Code does the comparison.
     */
    public record ThresholdCheck(String article, String measure, Operator operator, String limit,
                                 String policyQuote, String observed, Subject subject,
                                 Answer sameUnit, String claimQuote) {}

    /** Facts needed for the policy's deductible waiver condition, if it has one. */
    public record Waiver(Answer notAtFault, Answer thirdPartyIdentified, Answer thirdPartyInsured,
                         List<String> claimQuotes) {
        public Waiver {
            claimQuotes = List.copyOf(claimQuotes);
        }
    }

    public record LossItem(String item, String reason, LossStatus status, String claimQuote) {}
}
