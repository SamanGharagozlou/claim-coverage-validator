package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.*;

import java.util.ArrayList;
import java.util.List;

import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Answer.*;
import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Status.*;

/**
 * Made-up documents (fictional insurer) and a builder for model answers about them.
 * The default answer is a correct analysis of {@link #CLAIM}: covered, deductible waived.
 */
final class Analyses {
    static final String POLICY = """
            Tulip Mutual - Private Car Policy

             Policy Number:     TM-2025-0001
             Policy Holder:     Sam Example

             Period of Cover:   1 March 2025 - 28 February 2026
             Deductible:        EUR 300.00

             Cover:
               Article 2.1 - Liability towards third parties up to EUR 2,500,000
               Article 2.2 - Own damage caused by collision, storm or hail
               Article 2.3 - Theft of the insured car

             Exclusions:
               Article 4.1 - Damage caused deliberately by the insured
               Article 4.2 - Driving with a blood alcohol level above 0.2
               Article 4.3 - Use of the car in organised speed contests

             Special Conditions:
               No deductible applies when another road user is fully at fault,
               is identified, and is insured.
            """;

    static final String CLAIM = """
            Tulip Mutual - Claim Form

             Policy Number:     TM-2025-0001
             Date of Incident:  9 June 2025

             Description:
               The insured car was parked outside the insured's home when a
               reversing delivery van hit the left side. The van driver accepted
               full responsibility in writing. A test showed a blood alcohol
               level of 0,9 for the insured, who was sitting in the car.

             Damage:            EUR 1,900 (left door, mirror, roof box)
             Other Party:       Identified, insured with ExampleSure
            """;

    static final CoverageDecider.Documents DOCS = new CoverageDecider.Documents("pol-1", POLICY, "clm-1", CLAIM);

    String policyNumber = "TM-2025-0001";
    String policyNumberQuote = "Policy Number:     TM-2025-0001";
    String claimPolicyNumber = "TM-2025-0001";
    String claimPolicyNumberQuote = "Policy Number:     TM-2025-0001";
    String start = "2025-03-01", end = "2026-02-28", periodQuote = "1 March 2025 - 28 February 2026";
    String amount = "300.00", currency = "EUR", deductibleQuote = "Deductible:        EUR 300.00";
    String waiverCondition = "No deductible applies when another road user is fully at fault, is identified, and is insured.";
    String incident = "2025-06-09", incidentQuote = "Date of Incident:  9 June 2025";
    final List<ClauseAssessment> coverages = new ArrayList<>(List.of(
            new ClauseAssessment("2.1", "No liability claim.", DOES_NOT_APPLY,
                    "Article 2.1 - Liability towards third parties up to EUR 2,500,000", ""),
            new ClauseAssessment("2.2", "Collision damage to the insured car.", APPLIES,
                    "Article 2.2 - Own damage caused by collision, storm or hail",
                    "a reversing delivery van hit the left side"),
            new ClauseAssessment("2.3", "Nothing stolen.", DOES_NOT_APPLY, "Article 2.3 - Theft of the insured car", "")));
    final List<ClauseAssessment> exclusions = new ArrayList<>(List.of(
            new ClauseAssessment("4.1", "Caused by another driver.", DOES_NOT_APPLY,
                    "Article 4.1 - Damage caused deliberately by the insured",
                    "The van driver accepted full responsibility in writing."),
            new ClauseAssessment("4.2", "The insured was not driving.", DOES_NOT_APPLY,
                    "Article 4.2 - Driving with a blood alcohol level above 0.2", "The insured car was parked"),
            new ClauseAssessment("4.3", "No speed contest mentioned.", DOES_NOT_APPLY,
                    "Article 4.3 - Use of the car in organised speed contests", "")));
    final List<ThresholdCheck> thresholds = new ArrayList<>();
    Answer notAtFault = YES, identified = YES, insured = YES;
    List<String> waiverQuotes = List.of("The van driver accepted full responsibility in writing.",
            "Identified, insured with ExampleSure");
    final List<LossItem> lossItems = new ArrayList<>(List.of(
            new LossItem("left door", "Collision damage.", LossStatus.COVERED, "left door"),
            new LossItem("mirror", "Collision damage.", LossStatus.COVERED, "mirror")));

    ClaimAnalysis build() {
        return new ClaimAnalysis(
                new PolicyFacts(new Quoted(policyNumber, policyNumberQuote), new Period(start, end, periodQuote),
                        new Deductible(amount, currency, deductibleQuote), waiverCondition),
                new ClaimFacts(new Quoted(claimPolicyNumber, claimPolicyNumberQuote), new Quoted(incident, incidentQuote)),
                coverages, exclusions, thresholds,
                new Waiver(notAtFault, identified, insured, waiverQuotes), lossItems);
    }

    Analyses exclusion(String article, Status status, String claimQuote) {
        for (int i = 0; i < exclusions.size(); i++) {
            var e = exclusions.get(i);
            if (e.article().equals(article)) {
                exclusions.set(i, new ClauseAssessment(article, "Test reason.", status, e.policyQuote(), claimQuote));
            }
        }
        return this;
    }

    Analyses alcohol(String observed, Subject subject, Answer sameUnit, String claimQuote) {
        thresholds.add(new ThresholdCheck("4.2", "blood alcohol level", Operator.GT, "0.2",
                "blood alcohol level above 0.2", observed, subject, sameUnit, claimQuote));
        return this;
    }
}
