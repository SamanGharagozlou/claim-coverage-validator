package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;
import static org.junit.jupiter.api.Assertions.*;

class MotorReviewTest {
    private static final String TERMS = """
            Vehicle insurance policy - Harbour Plan
            Policy number: QZ-991
            Policy holder: Example Person
            Coverage level: Platinum
            Period of insurance: 2034-01-01 to 2034-12-31
            Annual premium: EUR 612.00
            Deductible: EUR 418
            Coverages purchased:
            Article 2 - Third party liability up to EUR 120000
            Article 9 - Damage to your vehicle (fire, collision, theft)
            Article 11 - Legal assistance for vehicle use
            Article 15 - Roadside assistance in Europe
            Exclusions:
            Article 22 - Damage during racing, time trials or other competitive driving events
            Article 27 - Driving under the influence of alcohol (BAC > 0.37) or controlled substances
            Article 31 - Use of the vehicle for commercial purposes or hire without prior written endorsement
            Special conditions:
            The deductible is waived if the insured is not at fault and the other driver is insured and identified.
            """;
    private static final String CLAIM = """
            Insurance claim - Motor
            Policy reference: QZ-991
            Policy holder: Example Person
            Date of loss: 14 May 2034
            Incident type: Collision
            Estimated damage: EUR 840 (front bumper)
            """;
    private static final String TESTED = """
            The insured vehicle struck a loading ramp. No other vehicle was involved.
            A breath test recorded a BAC of 0.44 for the policyholder.
            Alcohol screening: Positive, BAC 0.440
            """;

    private Assessment evaluate(String policy, String claim) {
        var parser = new DocumentParser();
        return new CoverageRules().assess(parser.policy(new Document("P", POLICY, policy)),
                parser.claim(new Document("C", Source.CLAIM, claim)));
    }

    @Test
    void itemizedPolicyAndReportSupportNoFaultWithoutIncludingAdministrativeDetails() {
        var result = evaluate(TERMS, CLAIM + """
                My car was stationary. Another car struck the rear of my car.
                The other driver admitted responsibility.
                Third party: identified, insured with Example Mutual
                Alcohol screening: Negative
                """);
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals("Article 9", result.applicableCoverage());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), result.deductible());
        assertFalse(result.requiresReview());
        assertFalse(result.evidence().stream().anyMatch(e -> e.quote().contains("Example Person")
                || e.quote().contains("premium") || e.field().equals("Article 11")));
    }

    @Test
    void narratorsTestSubjectAndSummaryNeedAnExplainedInference() {
        var result = evaluate(TERMS, CLAIM + TESTED);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 27", Status.APPLIED)), result.applicableExclusions());
        assertTrue(result.notes().contains("assum"));
        assertTrue(result.notes().contains("scale"));
        assertFalse(result.notes().contains("first-person"));
        assertTrue(result.evidence().stream().anyMatch(e -> e.field().equals("policyholder BAC")));
        assertTrue(result.evidence().stream().anyMatch(e -> e.field().equals("BAC summary")));
        var cleared = evaluate(TERMS.replace("0.37", "0.44"), CLAIM + TESTED);
        assertEquals(COVERED, cleared.decision(), cleared.notes());
        assertEquals(new Money(new BigDecimal("418.00"), "EUR"), cleared.deductible());
        assertFalse(cleared.requiresReview());
        var conflict = evaluate(TERMS, CLAIM + TESTED.replace("0.440", "0.120"));
        assertEquals(UNCERTAIN, conflict.decision());
        assertTrue(conflict.notes().contains("conflicting"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"The policyholder was a passenger.", "A colleague was driving.",
            "The policyholder did not drive.", "The insured was in the passenger seat."})
    void thirdPersonInferenceCannotOverrideContraryEvidence(String contrary) {
        var result = evaluate(TERMS, CLAIM + contrary + "\n" + TESTED);
        assertEquals(UNCERTAIN, result.decision());
        assertTrue(result.notes().contains("driv"), result.notes());
        assertFalse(result.applicableExclusions().stream().anyMatch(e -> e.status() == Status.APPLIED));
    }

    @Test
    void participationClassificationRatherThanLocationDeterminesTheResult() {
        var result = evaluate(TERMS, CLAIM + """
                The insured car hit a wall at a private circuit.
                No lap times were recorded. There was no competition.
                Additional notes:
                Recreational track day only.
                """);
        assertEquals(UNCERTAIN, result.decision());
        assertEquals(List.of(new Exclusion("Article 22", Status.UNRESOLVED)), result.applicableExclusions());
        assertTrue(result.notes().contains("classification"));
        assertTrue(result.notes().contains("untimed"));
    }

    @Test
    void noGrantFromConditionalOrNegatedLists() {
        for (String phrase : List.of("fire, collision only while parked", "theft, not collision",
                "collision except during unloading", "fire, collision, terrorism subject to approval")) {
            var result = evaluate(TERMS.replace("fire, collision, theft", phrase), CLAIM + TESTED);
            assertEquals(UNCERTAIN, result.decision());
            assertTrue(result.notes().contains("unsupported POLICY"));
        }
    }

    private static final String SHORT_POLICY = """
            Policy number: QZ-991
            Coverage period: 2034-01-01 to 2034-12-31
            Deductible: EUR 418
            Article 9 - Collision damage to the insured vehicle is covered.
            Exclusions:
            Article 27 - Driving with BAC > 0.37
            """;
    private static final String SHORT_CLAIM = """
            Policy number: QZ-991
            Incident date: 2034-05-14
            Incident type: Collision
            Damage: Insured vehicle
            """;

    @Test
    void passengerCannotTriggerEvenWhenFirstPersonDrivingWasAsserted() {
        var result = evaluate(SHORT_POLICY, SHORT_CLAIM + """
                I was driving into town. Correction: I was the passenger, my partner was driving.
                My BAC was 0.8.
                """);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }

    @Test
    void doNotSilentlyApproveDamagingAlcoholEvidenceWithoutDriverAttribution() {
        var result = evaluate(SHORT_POLICY, SHORT_CLAIM + "Alcohol test: positive. The collision was reported.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }

    @Test
    void insurerWithoutIdentificationCannotWaive() {
        var result = evaluate(SHORT_POLICY + """
                Special conditions:
                The deductible is waived if the insured is not at fault and the other driver is identified and insured.
                """, SHORT_CLAIM + """
                I was not at fault.
                Third party: unidentified, insured with Northwind Mutual
                """);
        assertEquals(COVERED, result.decision());
        assertEquals(new Money(new BigDecimal("418.00"), "EUR"), result.deductible());
    }

    @Test
    void venueQualifierAndSubstanceAlternativeSurviveWrapping() {
        String terms = SHORT_POLICY.replace("Driving with BAC > 0.37",
                "Driving under the influence of alcohol (BAC > 0.37)\n or any controlled substance")
                + "Article 42 - Damage during races or competitive\n driving events on closed tracks\n"
                + "Article 48 - Use of a vehicle for commercial hire or reward\n without a prior written endorsement\n";
        var event = evaluate(terms, SHORT_CLAIM + "I participated in a race at a closed track.");
        assertEquals(NOT_COVERED, event.decision(), event.notes());
        assertEquals(List.of(new Exclusion("Article 42", Status.APPLIED)), event.applicableExclusions());
        var missingVenue = evaluate(terms, SHORT_CLAIM + "I was racing.");
        assertEquals(UNCERTAIN, missingVenue.decision());
        assertTrue(missingVenue.notes().contains("venue"));
        var drugs = evaluate(terms, SHORT_CLAIM + "The driver was impaired by drugs.");
        assertEquals(NOT_COVERED, drugs.decision());
        assertEquals(List.of(new Exclusion("Article 27", Status.APPLIED)), drugs.applicableExclusions());
        var delivery = evaluate(terms, SHORT_CLAIM + "I made paid deliveries without written endorsement.");
        assertEquals(NOT_COVERED, delivery.decision());
        assertEquals(List.of(new Exclusion("Article 48", Status.APPLIED)), delivery.applicableExclusions());
    }


    @ParameterizedTest
    @ValueSource(strings = {"Policy suspended during winter", "Coverage level: Standard only when parked",
            "Roadside assistance subject to a condition that all cover is void after sunset"})
    void materialConditionsCannotHideInsideMetadataOrOtherGrants(String condition) {
        String policy = condition.startsWith("Roadside")
                ? TERMS.replace("Roadside assistance in Europe", condition) : condition + "\n" + SHORT_POLICY;
        var result = evaluate(policy, SHORT_CLAIM);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.notes().contains("unsupported POLICY"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"identified, insured with unknown", "an anonymous motorist, insured",
            "identified, possibly insured", "identified, insurance pending"})
    void ambiguousPartyDetailsDoNotSatisfyWaiver(String statement) {
        var result = evaluate(TERMS, CLAIM + "I was not at fault.\nThird party: " + statement);
        assertEquals(COVERED, result.decision());
        assertNull(result.deductible(), result.notes());
        assertTrue(result.requiresReview());
    }

    @Test
    void negativeDrugScreenConflictsWithReportedDrugImpairment() {
        var result = evaluate(TERMS, CLAIM + "The driver was impaired by drugs.\nDrug test: Negative");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.notes().contains("conflicting"));
    }

    @Test
    void screeningWithoutNumericLimitIsNotProofOfImpairmentOrClearance() {
        String policy = SHORT_POLICY.replace("with BAC > 0.37", "under the influence of drugs");
        var result = evaluate(policy, SHORT_CLAIM + "Drug test: Positive");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 27", Status.UNRESOLVED)), result.applicableExclusions());
    }

    @Test
    void otherPersonsReadingInSummaryCannotCorroborateThePolicyholder() {
        var result = evaluate(TERMS, CLAIM + TESTED.replace("BAC 0.440", "BAC 0.440 for the other driver"));
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.evidence().stream().anyMatch(e -> e.field().equals("third-party BAC")));
    }

    @Test
    void bodyPartOnAnotherVehicleCannotEstablishInsuredDamage() {
        var result = evaluate(TERMS, CLAIM.replace("front bumper", "front bumper of another car"));
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }


    @Test
    void screeningLabelCanSupplyTheActor() {
        var result = evaluate(TERMS, CLAIM + TESTED.replace("Alcohol screening:", "Alcohol test of the other driver:"));
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.evidence().stream().anyMatch(e -> e.field().equals("third-party BAC")));
    }

    @Test
    void timeTrialCannotHideBesideACollision() {
        var result = evaluate(TERMS, CLAIM + "I collided with a fence during a time trial.");
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 22", Status.APPLIED)), result.applicableExclusions());
    }

    @Test
    void administrativeNamesAreNotMaterialTermsOrEvidence() {
        String policy = SHORT_POLICY + "Insurer: Example Limited\nAddress: 4 Limit Way";
        var result = evaluate(policy, SHORT_CLAIM);
        assertEquals(COVERED, result.decision(), result.notes());
        assertFalse(result.evidence().stream().anyMatch(e -> e.quote().contains("Limit")));
    }

    @Test
    void missingDriverAndAnUnattributedSummaryDoNotEstablishWhoDrove() {
        var result = evaluate(TERMS, CLAIM + "Third party: none\n" + TESTED.substring(TESTED.indexOf("A breath")));
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.notes().contains("who was driving"));
    }

    @Test
    void passengerCannotEstablishQualitativeDriverImpairment() {
        var result = evaluate(TERMS, CLAIM + "The policyholder was a passenger. The policyholder was impaired by drugs.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }

}
