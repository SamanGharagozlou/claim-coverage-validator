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

class NarrativeEvidenceTest {
    private static final String TERMS = """
            Policy number: M-32
            Coverage period: 2030-01-01 to 2030-12-31
            Deductible: EUR 190.75
            2.1 Collision damage to the insured vehicle.
            Exclusions
            4.1 Intentional damage by the policyholder.
            4.2 Driving with BAC above 0.53‰.
            4.3 Commercial use without prior written endorsement.
            4.4 Personal belongings are excluded.
            Special conditions
            The deductible is waived if the policyholder is not at fault and the third party is identified and insured.
            """;
    private static final String HEADER = """
            Policy number: M-32
            Incident date: 2030-05-04
            Incident type: Collision
            Damage: Insured vehicle
            """;
    private static final String TRIP = "I charge clients a delivery fee. I was taking a vase to a customer.";
    private static final String GRANT = "My insurer sent me a written endorsement for deliveries dated 3 May 2030.";
    private static final String FAULT = "I was not at fault.\nThird party identified: Yes\nThird party insured: Unknown";
    private static final String WAIVED = FAULT.replace("Unknown", "Yes");

    private Assessment assess(String policy, String report) {
        var parser = new DocumentParser();
        return new CoverageRules().assess(parser.policy(new Document("p", POLICY, policy)),
                parser.claim(new Document("c", CLAIM, report)));
    }

    private Assessment evaluate(String narrative) {
        return assess(TERMS, HEADER + narrative);
    }

    private void unresolved(Assessment result, String clause) {
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertEquals(Confidence.LOW, result.confidence());
        assertEquals(List.of(new Exclusion(clause, Status.UNRESOLVED)), result.applicableExclusions(), result.notes());
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "\n"})
    void permissionChangesWhichQuestionRemainsOpen(String separator) {
        String trip = TRIP.replace(". ", "." + separator);
        var unknown = evaluate(trip + separator + "I was stationary." + separator + "I cannot confirm the endorsement.\n" + FAULT);
        unresolved(unknown, "Article 4.3");
        assertTrue(unknown.notes().contains("endorsement"));
        var permitted = evaluate(trip + separator + GRANT + "\n" + FAULT);
        assertEquals(COVERED, permitted.decision(), permitted.notes());
        assertTrue(permitted.requiresReview());
        assertNull(permitted.deductible());
        assertTrue(permitted.notes().contains("endorsement"));
        assertTrue(permitted.notes().contains("third-party insurance"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"I never asked for a written endorsement.", "I applied for a written endorsement.",
            "The other driver had a written endorsement.", "My insurer sent me a written endorsement for taxi work dated 2 May 2030.",
            "My insurer sent me a written endorsement for deliveries dated 5 May 2030.",
            "My insurer sent me a written endorsement for deliveries dated 4 May 2030.",
            "My insurer sent me a written endorsement for deliveries dated 31 April 2030.",
            "My insurer sent me a written endorsement for deliveries dated 3 May 2030. It was revoked.",
            "I was told my insurer sent me a written endorsement for deliveries dated 3 May 2030."})
    void ambiguousOrUnrelatedPermissionCannotClearTheTrip(String evidence) {
        unresolved(evaluate(TRIP + " " + evidence + "\n" + WAIVED), "Article 4.3");
    }

    @Test
    void deliveryPermissionCannotClearPassengerTransport() {
        var result = evaluate(TRIP + " " + GRANT + "\nI drove a passenger for a fare.\n" + WAIVED);
        unresolved(result, "Article 4.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving when the other driver charged a customer a delivery fee.",
            "I was driving to collect a parcel. I paid a delivery fee.",
            "I was driving to work. Last year I charged customers a delivery fee.",
            "I was driving. I did not charge customers a delivery fee.",
            "I was at a standstill. It was raining.", "I was at a standstill.\nIt was raining."})
    void unrelatedAndBackgroundFactsDoNotBlockAnEstablishedWaiver(String text) {
        var result = evaluate(text + "\n" + WAIVED);
        assertEquals(COVERED, result.decision(), result.notes());
        assertFalse(result.requiresReview());
        assertEquals(new BigDecimal("0.00"), result.deductible().amount());
    }

    @Test
    void unrelatedPolicyHasNoCommercialRestriction() {
        var result = assess(TERMS.replace("4.3 Commercial use without prior written endorsement.", ""),
                HEADER + TRIP + "\n" + WAIVED);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
    }

    @Test
    void unparsedContextKeepsTheAllegationAndItsLineWithoutApplyingIt() {
        var result = evaluate("A handwritten addendum was attached.\nA witness said I reversed into a van on purpose.");
        unresolved(result, "Article 4.1");
        assertTrue(result.notes().contains("unsupported CLAIM line 5"));
        assertTrue(result.notes().contains("line 6"));
    }

    @Test
    void aMaterialUnknownStillBlocksACompleteDecision() {
        var result = evaluate("A handwritten addendum was attached.\nI deliberately damaged my vehicle.");
        unresolved(result, "Article 4.1");
        assertFalse(result.notes().contains(" applies:"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"A witness alleged I reversed into a van on purpose.",
            "He says I reversed into his car on purpose. I deny it."})
    void separateSpeechFromDirectIntent(String allegation) {
        unresolved(evaluate(allegation), "Article 4.1");
        var admission = evaluate("I reversed into a van on purpose.");
        assertEquals(NOT_COVERED, admission.decision());
        assertEquals(List.of(new Exclusion("Article 4.1", Status.APPLIED)), admission.applicableExclusions());
    }

    @Test
    void explicitLossScopeAndNoOtherPartyDetermineTheAmount() {
        var single = evaluate("I hit a bollard. My phone broke but I am only claiming for the car.\n"
                + "No other vehicle or person was involved.");
        assertEquals(COVERED, single.decision(), single.notes());
        assertEquals(new BigDecimal("190.75"), single.deductible().amount());
        var mixed = assess(TERMS, HEADER.replace("Damage: Insured vehicle",
                "Losses claimed: Insured vehicle and personal belongings")
                + "I hit a barrier. I am claiming for those as well as for the car.\nNo other person or vehicle was involved.");
        assertEquals(PARTIAL, mixed.decision(), mixed.notes());
        assertEquals(new BigDecimal("190.75"), mixed.deductible().amount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"The police traced the other driver.", "Two days later the police identified him from the plate."})
    void laterIdentificationCanCompleteTheWaiverButNeedsSeparateInsurance(String resolution) {
        String text = "The driver refused to give his name. " + resolution + " I was not to blame.";
        var pending = evaluate(text);
        assertEquals(COVERED, pending.decision(), pending.notes());
        assertTrue(pending.requiresReview());
        assertNull(pending.deductible());
        assertFalse(pending.notes().contains("third-party identification"));
        var resolved = evaluate(text + " His insurer confirmed his policy was in force on the day of the collision.");
        assertEquals(COVERED, resolved.decision());
        assertNotNull(resolved.deductible(), resolved.notes());
        assertEquals(new BigDecimal("0.00"), resolved.deductible().amount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"The police never identified the other driver.",
            "The police closed the investigation without ever tracing her."})
    void unsuccessfulIdentificationDefeatsWaiverEvenWithoutAnInsuranceAnswer(String resolution) {
        var result = evaluate("I was stationary. The driver drove away. " + resolution);
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals(new BigDecimal("190.75"), result.deductible().amount());
        assertFalse(result.requiresReview());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was stationary when the police traced a witness.",
            "I was stationary. The police may have traced the other driver.",
            "I was stationary. Police tracing the other driver. His insurer confirmed his policy was valid at impact.",
            "I was stationary. The police traced him. His insurer did not confirm his policy was in force on the day of the collision.",
            "I was stationary. The police identified him. My insurer confirmed my policy was valid at impact.",
            "I was stationary. The police traced him. His insurer confirmed his policy was in force after the collision.",
            "I was stationary. The police identified him. His insurer confirmed his policy was valid at impact but it was disputed."})
    void noWaiverFromAnUnrelatedPartyOrQuestionableInsurance(String facts) {
        var result = evaluate("The driver refused to give his name. " + facts + " I was not at fault.");
        assertTrue(result.requiresReview(), result.notes());
        assertNull(result.deductible());
    }

    @Test
    void contradictoryIdentificationRemainsOpen() {
        var result = evaluate("The police never identified the other driver.\n" + WAIVED);
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertTrue(result.notes().contains("conflicting identification"));
    }

    @Test
    void unresolvedMeasurementNeedsAttributionEvenIfTheNarrativeIsOneLine() {
        var result = evaluate("I was driving. The police took a blood sample and the lab result was 0.79‰.");
        unresolved(result, "Article 4.2");
        assertNull(result.deductible());
    }

    @Test
    void noIntentFromHearsayOrAnUnrelatedManeuver() {
        var report = evaluate("A witness said I reversed into a van on purpose. I was reversing out of a space.");
        unresolved(report, "Article 4.1");
        assertNotEquals(NOT_COVERED, evaluate("I reversed into a parking space on purpose.").decision());
        assertNotEquals(NOT_COVERED, evaluate("I reversed into a bay on purpose.").decision());
    }

    @Test
    void aReversedOrderMustNotMakeAContradictoryLossRequestDecisive() {
        var result = assess(TERMS, HEADER.replace("Damage: Insured vehicle",
                "I am only claiming for my car.\nLosses claimed: Insured vehicle and personal belongings"));
        assertTrue(result.requiresReview());
        assertEquals(UNCERTAIN, result.decision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was working a delivery shift paid per order.",
            "I was on my delivery shift (paid per delivery).", "I was bringing a package to a client."})
    void indirectDeliveryEvidenceAloneCanOnlyRaiseAQuestion(String text) {
        unresolved(evaluate(text + " I had no written endorsement.\n" + WAIVED), "Article 4.3");
    }

    @Test
    void anotherSpeakerBreaksTheIdentificationChain() {
        var result = evaluate("The driver drove off. I was talking to a passenger. The police traced him. "
                + "His insurer confirmed his policy was valid at impact. I was not at fault.");
        assertTrue(result.requiresReview(), result.notes());
        assertNull(result.deductible());
    }

    @Test
    void expiryOfTheEndorsementDoesNotAuthorizeDelivery() {
        var result = evaluate(TRIP + " " + GRANT + " The endorsement expired before the accident.\n" + WAIVED);
        unresolved(result, "Article 4.3");
    }
}
