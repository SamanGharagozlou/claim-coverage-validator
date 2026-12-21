package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.ClauseAssessment;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.LossItem;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.LossStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Answer.*;
import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Status.*;
import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Subject.*;
import static io.github.samangharagozlou.claimcoverage.decision.Verdict.Confidence.*;
import static io.github.samangharagozlou.claimcoverage.decision.Verdict.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

class CoverageDeciderTest {
    private static final Verdict.Trace TRACE = new Verdict.Trace("test-model", "assess-v2", 1, Verdict.PayoutCheck.NOT_RUN);
    private final CoverageDecider decider = new CoverageDecider();

    private Verdict decide(Analyses a) {
        return decider.decide(Analyses.DOCS, a.build(), TRACE);
    }

    private static boolean notesMention(Verdict v, String text) {
        return v.notes().stream().anyMatch(n -> n.contains(text));
    }

    // --- Clear cases -------------------------------------------------------------------

    @Test
    void coveredWithDeductibleWaived() {
        var v = decide(new Analyses());
        assertEquals(COVERED, v.decision());
        assertEquals(new BigDecimal("0.00"), v.deductible().amount());
        assertEquals("EUR", v.deductible().currency());
        assertEquals(HIGH, v.confidence());
        assertFalse(v.requiresReview());
        assertEquals("2.2", v.applicableCoverage().get(0).article());
        assertTrue(v.applicableExclusions().isEmpty());
    }

    @Test
    void evidenceHoldsOnlyTheQuotesBehindTheDecision() {
        var v = decide(new Analyses());
        var quotes = v.evidence().stream().map(Verdict.Evidence::quote).toList();
        assertTrue(quotes.contains("Article 2.2 - Own damage caused by collision, storm or hail"));
        assertTrue(quotes.contains("a reversing delivery van hit the left side"));
        assertTrue(quotes.contains("Identified, insured with ExampleSure"));
        assertFalse(quotes.contains("Article 4.3 - Use of the car in organised speed contests"));
        assertFalse(quotes.contains("Article 2.3 - Theft of the insured car"));
        assertTrue(v.evidence().size() <= 6, "evidence should be short, was " + v.evidence().size());
    }

    @Test
    void verifiedExclusionMeansNotCovered() {
        var v = decide(new Analyses().exclusion("4.1", APPLIES, "The insured car was parked"));
        assertEquals(NOT_COVERED, v.decision());
        assertEquals("4.1", v.applicableExclusions().get(0).article());
        assertEquals("APPLIES", v.applicableExclusions().get(0).status());
        assertNull(v.deductible());
        assertEquals(HIGH, v.confidence());
    }

    @Test
    void outsideCoveragePeriodIsNotCovered() {
        var a = new Analyses();
        a.incident = "2024-06-09";
        a.incidentQuote = "the left side";
        // A date whose year is not in its quote is not trusted.
        assertEquals(UNCERTAIN, decide(a).decision());

        var b = new Analyses();
        b.start = "2025-07-01";
        var v = decide(b);
        assertEquals(NOT_COVERED, v.decision());
        assertTrue(notesMention(v, "outside the coverage period"));
    }

    @Test
    void claimForAnotherPolicyIsRejected() {
        var a = new Analyses();
        a.claimPolicyNumber = "TM-2025-0001X";
        a.claimPolicyNumberQuote = "Policy Number:     TM-2025-0001";
        // Value not stated in its quote: not trusted, so no 422, but flagged.
        var v = decide(a);
        assertTrue(notesMention(v, "policy number could not be matched"));
        assertEquals(LOW, v.confidence());

        var mismatch = new CoverageDecider.Documents("p", Analyses.POLICY, "c",
                Analyses.CLAIM.replace("TM-2025-0001", "TM-2025-0999"));
        var b = new Analyses();
        b.claimPolicyNumber = "TM-2025-0999";
        b.claimPolicyNumberQuote = "Policy Number:     TM-2025-0999";
        assertThrows(PolicyMismatchException.class, () -> decider.decide(mismatch, b.build(), TRACE));
    }

    // --- The model cannot invent or skip -------------------------------------------------

    @Test
    void inventedClaimQuoteForAnExclusionGivesUncertain() {
        var v = decide(new Analyses().exclusion("4.1", APPLIES, "I crashed on purpose"));
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(v.applicableExclusions().get(0).reason().contains("could not be verified"));
    }

    @Test
    void inventedQuoteBehindDoesNotApplyAlsoGivesUncertain() {
        var v = decide(new Analyses().exclusion("4.3", DOES_NOT_APPLY, "I was not racing"));
        assertEquals(UNCERTAIN, v.decision());
    }

    @Test
    void exclusionThatAppliesWithoutAClaimQuoteGivesUncertain() {
        var v = decide(new Analyses().exclusion("4.3", APPLIES, ""));
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(v.applicableExclusions().get(0).reason().contains("quoted no claim text"));
    }

    @Test
    void skippedExclusionGivesUncertain() {
        var a = new Analyses();
        a.exclusions.removeIf(e -> e.article().equals("4.3"));
        var v = decide(a);
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(notesMention(v, "did not assess article(s) 4.3"));
    }

    @Test
    void inventedArticleGivesUncertain() {
        var a = new Analyses();
        a.exclusions.add(new ClauseAssessment("9.9", "Made up.", DOES_NOT_APPLY,
                "Article 4.3 - Use of the car in organised speed contests", ""));
        assertEquals(UNCERTAIN, decide(a).decision());
    }

    @Test
    void unclearExclusionGivesUncertainWithEvidenceAndReview() {
        var v = decide(new Analyses().exclusion("4.3", UNCLEAR, "The insured car was parked"));
        assertEquals(UNCERTAIN, v.decision());
        assertEquals(LOW, v.confidence());
        assertTrue(v.requiresReview());
        assertEquals("UNCLEAR", v.applicableExclusions().get(0).status());
        assertFalse(v.evidence().isEmpty());
        assertTrue(notesMention(v, "Article 4.3 may apply"));
    }

    @Test
    void unverifiableIncidentDateGivesUncertain() {
        var a = new Analyses();
        a.incident = "";
        assertEquals(UNCERTAIN, decide(a).decision());
    }

    @Test
    void coverageWithInventedClaimQuoteGivesUncertain() {
        var a = new Analyses();
        a.coverages.set(1, new ClauseAssessment("2.2", "Collision.", APPLIES,
                "Article 2.2 - Own damage caused by collision, storm or hail", "a truck hit me"));
        assertEquals(UNCERTAIN, decide(a).decision());
    }

    @Test
    void noApplicableCoverageIsNotCoveredButReviewed() {
        var a = new Analyses();
        a.coverages.set(1, new ClauseAssessment("2.2", "Not own damage.", DOES_NOT_APPLY,
                "Article 2.2 - Own damage caused by collision, storm or hail", ""));
        var v = decide(a);
        assertEquals(NOT_COVERED, v.decision());
        assertTrue(v.requiresReview());
    }

    // --- Numbers are compared in code ---------------------------------------------------

    @Test
    void alcoholAboveLimitExcludesEvenIfTheModelSaysOtherwise() {
        var v = decide(new Analyses().alcohol("0.9", POLICYHOLDER, YES, "blood alcohol level of 0,9 for the insured"));
        assertEquals(NOT_COVERED, v.decision());
        assertTrue(v.applicableExclusions().get(0).reason().startsWith("Checked in code"));
        assertTrue(v.evidence().stream().anyMatch(e -> e.quote().equals("blood alcohol level of 0,9 for the insured")));
    }

    @Test
    void valueAtTheLimitIsNotAboveIt() {
        var docs = new CoverageDecider.Documents("p", Analyses.POLICY, "c", Analyses.CLAIM.replace("0,9", "0,2"));
        var a = new Analyses().alcohol("0.2", POLICYHOLDER, YES, "blood alcohol level of 0,2 for the insured");
        assertEquals(COVERED, decider.decide(docs, a.build(), TRACE).decision());
    }

    @Test
    void modelSaysAppliesButNumberIsBelowLimitGivesUncertain() {
        var docs = new CoverageDecider.Documents("p", Analyses.POLICY, "c", Analyses.CLAIM.replace("0,9", "0,1"));
        var a = new Analyses().exclusion("4.2", APPLIES, "blood alcohol level of 0,1 for the insured")
                .alcohol("0.1", POLICYHOLDER, YES, "blood alcohol level of 0,1 for the insured");
        assertEquals(UNCERTAIN, decider.decide(docs, a.build(), TRACE).decision());
    }

    @Test
    void someoneElsesMeasurementGivesUncertain() {
        var v = decide(new Analyses().alcohol("0.9", OTHER_PERSON, YES, "blood alcohol level of 0,9 for the insured"));
        assertEquals(UNCERTAIN, v.decision());
    }

    @Test
    void numberNotInItsQuoteGivesUncertain() {
        var v = decide(new Analyses().alcohol("0.1", POLICYHOLDER, YES, "blood alcohol level of 0,9 for the insured"));
        assertEquals(UNCERTAIN, v.decision());
    }

    @Test
    void unitNotConfirmedButModelAgreesStillExcludes() {
        var a = new Analyses().exclusion("4.2", APPLIES, "blood alcohol level of 0,9 for the insured")
                .alcohol("0.9", POLICYHOLDER, ClaimAnalysis.Answer.UNKNOWN, "blood alcohol level of 0,9 for the insured");
        assertEquals(NOT_COVERED, decide(a).decision());
    }

    // --- Deductible ---------------------------------------------------------------------

    @Test
    void unknownWaiverFactKeepsDecisionButNoDeductible() {
        var a = new Analyses();
        a.insured = ClaimAnalysis.Answer.UNKNOWN;
        var v = decide(a);
        assertEquals(COVERED, v.decision());
        assertNull(v.deductible());
        assertTrue(v.requiresReview());
        assertEquals(LOW, v.confidence());
    }

    @Test
    void failedWaiverUsesStandardDeductible() {
        var a = new Analyses();
        a.notAtFault = NO;
        var v = decide(a);
        assertEquals(COVERED, v.decision());
        assertEquals(0, new BigDecimal("300").compareTo(v.deductible().amount()));
        assertEquals(HIGH, v.confidence());
    }

    @Test
    void deductibleWrittenInWordsIsStillGrounded() {
        var docs = new CoverageDecider.Documents("p",
                Analyses.POLICY.replace("Deductible:        EUR 300.00", "Deductible: 300 euros"), "c", Analyses.CLAIM);
        var a = new Analyses();
        a.notAtFault = NO;
        a.deductibleQuote = "Deductible: 300 euros";
        assertEquals(0, new BigDecimal("300").compareTo(decider.decide(docs, a.build(), TRACE).deductible().amount()));
    }

    @Test
    void deductibleNotStatedInItsQuoteIsNotTrusted() {
        var a = new Analyses();
        a.notAtFault = NO;
        a.amount = "30.00";
        var v = decide(a);
        assertNull(v.deductible());
        assertTrue(v.requiresReview());
    }

    // --- Loss items ---------------------------------------------------------------------

    @Test
    void mixedLossItemsArePartial() {
        var a = new Analyses();
        a.lossItems.add(new LossItem("roof box", "Accessories are not insured.", LossStatus.EXCLUDED, "roof box"));
        var v = decide(a);
        assertEquals(PARTIAL, v.decision());
        assertTrue(notesMention(v, "roof box"));
    }

    @Test
    void unclearLossItemGivesUncertain() {
        var a = new Analyses();
        a.lossItems.add(new LossItem("roof box", "Unclear.", LossStatus.UNCLEAR, "roof box"));
        assertEquals(UNCERTAIN, decide(a).decision());
    }

    @Test
    void sameInputGivesSameVerdict() {
        ClaimAnalysis analysis = new Analyses().build();
        assertEquals(decider.decide(Analyses.DOCS, analysis, TRACE), decider.decide(Analyses.DOCS, analysis, TRACE));
    }
}
