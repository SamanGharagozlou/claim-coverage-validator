package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MotorApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private String fixture(String name) throws Exception {
        return Files.readString(Path.of("examples/motor", name + ".txt"));
    }

    private String upload(String path, String key, String text) throws Exception {
        var response = mvc.perform(post(path).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("text", text))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get(key).asString();
    }

    private Assessment assess(String policyText, String claimText) throws Exception {
        String policy = upload("/policies", "policy_id", policyText);
        String claim = upload("/claims", "claim_id", claimText);
        Assessment result = validate(policy, claim);
        for (Evidence e : result.evidence()) {
            assertEquals(e.sourceType() == POLICY ? policy : claim, e.documentId());
            String original = e.sourceType() == POLICY ? policyText : claimText;
            assertEquals(original.lines().toList().get(e.line() - 1), e.quote());
        }
        return result;
    }

    private Assessment validate(String policy, String claim) throws Exception {
        byte[] pair = json.writeValueAsBytes(Map.of("policy_id", policy, "claim_id", claim));
        var response = mvc.perform(post("/validate").contentType(APPLICATION_JSON).content(pair))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readValue(response.getContentAsByteArray(), Assessment.class);
    }

    private void cited(Assessment result, Source source, int... lines) {
        for (int line : lines) {
            assertTrue(result.evidence().stream().anyMatch(e -> e.sourceType() == source && e.line() == line),
                    "Missing " + source + " line " + line);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Incident date | missing incident date",
            "Policy number | the claim document (missing reference, provide one valid policy number)",
            "Incident type | whether the incident was a collision",
            "Damage | damage to the insured vehicle"
    })
    void missingPrerequisiteDoesNotImplicateAnExclusion(String field, String reason) throws Exception {
        String report = Files.readString(Path.of("examples/review/driver.txt"));
        var result = assess(fixture("policy"), report.replaceFirst("(?m)^" + field + ": .*\\R", ""));
        assertEquals(UNCERTAIN, result.decision());
        assertEquals(Confidence.LOW, result.confidence());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertEquals(List.of(), result.applicableExclusions());
        assertEquals("Review required. Verify " + reason + ".", result.notes());
        cited(result, POLICY, 10, 11, 16, 17);
    }

    @Test
    void dateProblemsAreReportedOnce() throws Exception {
        String report = fixture("queue");
        var invalid = assess(fixture("policy"), report.replace("April 4, 2028", "2028-02-31"));
        var conflicting = assess(fixture("policy"), report + "Incident date: 2028-03-05");
        assertEquals("Review required. Verify invalid incident date.", invalid.notes());
        assertEquals("Review required. Verify duplicate or conflicting incident date.", conflicting.notes());
        for (var result : List.of(invalid, conflicting)) {
            assertEquals(UNCERTAIN, result.decision());
            assertEquals(List.of(), result.applicableExclusions());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Police report: No alcohol or drugs were involved.",
            "The driver was sober. The other driver's BAC was 0.9‰.", "The other driver was impaired by drugs."})
    void negativeOrUnrelatedEvidenceDoesNotImplicateTheDriver(String statement) throws Exception {
        var result = assess(fixture("policy"), fixture("queue").replace("Date of incident: April 4, 2028", statement));
        assertEquals(UNCERTAIN, result.decision());
        assertEquals(List.of(), result.applicableExclusions());
        cited(result, POLICY, 16, 17);
    }

    @Test
    void drugEvidenceDoesNotImplicateASeparateAlcoholClause() throws Exception {
        String policy = fixture("policy").replace(" or under the influence of controlled substances.",
                ".\n- Article 9.7: Driving under the influence of drugs.");
        var result = assess(policy, fixture("queue").replace("Date of incident: April 4, 2028", "Drug test: Positive"));
        assertEquals(List.of(new Exclusion("Article 9.7", Status.UNRESOLVED)), result.applicableExclusions());
        assertEquals(UNCERTAIN, result.decision());
        assertNull(result.deductible());
        cited(result, POLICY, 16, 17, 18);
    }

    @ParameterizedTest
    @ValueSource(strings = {"The driver's BAC was 0.81‰.", "Police report: BAC 0.81‰.",
            "The driver had been drinking.", "Drug test: Positive", "The driver was impaired by drugs.",
            "The driver's BAC was 0.81‰. The driver was impaired by drugs."})
    void relevantEvidenceKeepsOneUnresolvedCandidateWithoutADate(String indicator) throws Exception {
        String report = fixture("queue").replace("Date of incident: April 4, 2028", indicator);
        var result = assess(fixture("policy"), report);
        assertEquals(UNCERTAIN, result.decision());
        assertEquals(Confidence.LOW, result.confidence());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertEquals(List.of(new Exclusion("Article 8.3", Status.UNRESOLVED)), result.applicableExclusions());
        cited(result, POLICY, 16, 17);
        cited(result, CLAIM, 3);
    }

    @Test
    void waiverFollowsFaultAndInsuranceEvidence() throws Exception {
        var result = assess(fixture("policy"), fixture("queue"));
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals("Article 6.4", result.applicableCoverage());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), result.deductible());
        assertTrue(result.notes().contains("stationary"));
        assertFalse(result.requiresReview());
        cited(result, POLICY, 10, 11, 22, 23);
        cited(result, CLAIM, 5, 6, 8, 9);
        assertFalse(result.evidence().stream().anyMatch(e -> e.quote().contains("Cloudbank")));
    }

    @Test
    void repeatedNumericObservationSupportsExclusion() throws Exception {
        var result = assess(fixture("policy"), fixture("bollard"));
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals("Article 6.4", result.applicableCoverage());
        assertEquals(List.of(new Exclusion("Article 8.3", Status.APPLIED)), result.applicableExclusions());
        assertNull(result.deductible());
        assertTrue(result.notes().contains("0.78"));
        assertTrue(result.notes().contains("0.65"));
        cited(result, POLICY, 16, 17);
        cited(result, CLAIM, 3, 4, 6);
    }

    @Test
    void unresolvedEventCitesFactsForAndAgainstExclusion() throws Exception {
        var result = assess(fixture("policy"), fixture("session"));
        assertEquals(UNCERTAIN, result.decision());
        assertEquals("Article 6.4", result.applicableCoverage());
        assertEquals(List.of(new Exclusion("Article 8.2", Status.UNRESOLVED)), result.applicableExclusions());
        assertTrue(result.requiresReview());
        assertEquals(Confidence.LOW, result.confidence());
        assertNull(result.deductible());
        assertTrue(result.notes().contains("classification"));
        assertTrue(result.notes().contains("untimed"));
        cited(result, POLICY, 10, 11, 15);
        cited(result, CLAIM, 3, 4);
    }

    @Test
    void controllingTermsChangeOnlyTheReassessedPair() throws Exception {
        String policy = fixture("policy");
        String claim = upload("/claims", "claim_id", fixture("session"));
        String original = upload("/policies", "policy_id", policy);
        var before = validate(original, claim);
        assertEquals(UNCERTAIN, before.decision());
        String excluded = upload("/policies", "policy_id", policy + "Article 10.1: All track sessions are excluded.");
        String permitted = upload("/policies", "policy_id", policy + "Article 10.2: Noncompetitive track sessions are permitted.");
        var denied = validate(excluded, claim);
        assertEquals(NOT_COVERED, denied.decision(), denied.notes());
        assertEquals(List.of(new Exclusion("Article 10.1", Status.APPLIED)), denied.applicableExclusions());
        assertNull(denied.deductible());
        var allowed = validate(permitted, claim);
        assertEquals(COVERED, allowed.decision(), allowed.notes());
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), allowed.deductible());
        assertTrue(allowed.applicableExclusions().isEmpty());
        assertTrue(allowed.notes().contains("10.2"));
        cited(allowed, POLICY, 24);
        assertEquals(before, validate(original, claim));
    }

    @Test
    void distinguishUninsuredFromUnknownAndContradictoryInsurance() throws Exception {
        String policy = fixture("policy");
        String report = fixture("queue");
        var uninsured = assess(policy, report.replace("insured: Yes", "insured: No"));
        assertEquals(COVERED, uninsured.decision());
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), uninsured.deductible());
        assertFalse(uninsured.requiresReview());
        for (String text : List.of(report.replace("insured: Yes", "insured: Unknown"),
                report.replace("Third party insured: Yes", ""), report + "Third party insured: No")) {
            var pending = assess(policy, text);
            assertEquals(COVERED, pending.decision(), pending.notes());
            assertEquals(Confidence.LOW, pending.confidence());
            assertTrue(pending.requiresReview());
            assertTrue(pending.notes().contains("insurance"));
            assertNull(pending.deductible());
        }
    }

    @Test
    void mixedItemsNeedTwoEstablishedOutcomes() throws Exception {
        String policy = fixture("policy");
        String report = fixture("mixed");
        var result = assess(policy, report);
        assertEquals(PARTIAL, result.decision(), result.notes());
        assertFalse(result.requiresReview());
        assertEquals(List.of(new Exclusion("Article 8.5", Status.APPLIED)), result.applicableExclusions());
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), result.deductible());
        assertTrue(result.notes().contains("only to the vehicle"));
        cited(result, POLICY, 10, 11, 19);
        cited(result, CLAIM, 4);
        assertEquals(COVERED, assess(policy, report.replace(" and personal belongings", "")).decision());
        assertEquals(UNCERTAIN, assess(policy.replace("- Article 8.5: Personal belongings are excluded.", ""),
                report).decision());
        assertEquals(NOT_COVERED, assess(policy, report + "I intentionally damaged my car.").decision());
    }

    @Test
    void thresholdChangeAndSingleInconsistentMention() throws Exception {
        String policy = fixture("policy");
        String changed = fixture("bollard").replace("0.78", "0.65");
        var boundary = assess(policy, changed);
        assertEquals(COVERED, boundary.decision(), boundary.notes());
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), boundary.deductible());
        assertEquals(NOT_COVERED, assess(policy.replace("above", ">="), changed).decision());
        var conflicting = assess(policy, changed.replace("0.650", "0.780"));
        assertEquals(UNCERTAIN, conflicting.decision());
        assertTrue(conflicting.notes().contains("conflicting"));
        cited(conflicting, CLAIM, 4, 6);
        assertNull(conflicting.deductible());
    }


    @Test
    void waiverFollowsSubmittedConditionsAndDoesNotRelyOnAnAdmissionAlone() throws Exception {
        String policy = fixture("policy");
        String report = fixture("queue");
        for (String missing : List.of("stationary", "The other driver admitted fault.", "Third party identified: Yes")) {
            var result = assess(policy, report.replace(missing, ""));
            assertEquals(COVERED, result.decision(), result.notes());
            assertTrue(result.requiresReview());
            assertNull(result.deductible());
        }
        var fewerConditions = assess(policy.replace(" and insured.", "."), report.replace("insured: Yes", "insured: No"));
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), fewerConditions.deductible());
        var noWaiver = assess(policy.substring(0, policy.indexOf("Special conditions")), report);
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), noWaiver.deductible());
        var unknown = assess(policy, report.replace("Third party identified: Yes", "Third party: Insured by Lantern Mutual"));
        assertNull(unknown.deductible(), unknown.notes());
        assertTrue(unknown.requiresReview());
    }

    @Test
    void thirdPartyDetailsNeverCreateLiabilityCoverage() throws Exception {
        String policy = fixture("policy");
        String liability = fixture("queue").replace("Rear bumper of my car", "Third-party vehicle");
        assertEquals(UNCERTAIN, assess(policy, liability).decision());
        String incomplete = fixture("queue").replace("The other driver admitted fault.", "The other driver denied fault.");
        var result = assess(policy, incomplete);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
    }

    @Test
    void negatedDeliveriesCannotTriggerCommercialExclusion() throws Exception {
        String report = fixture("queue").replace("The other driver admitted fault.",
                "The other driver admitted fault. I did not make any paid deliveries. "
                        + "I did not have a written endorsement.");
        var result = assess(fixture("policy"), report);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), result.deductible());
        assertFalse(result.requiresReview());
        cited(result, POLICY, 18, 22, 23);
        cited(result, CLAIM, 6, 8, 9);
    }

    @Test
    void deliveringForPaymentCountsAsPaidUseWithoutEndorsement() throws Exception {
        String report = fixture("queue").replace("The other driver admitted fault.",
                "The other driver admitted fault. I was delivering food for payment "
                        + "without a written endorsement.");
        var result = assess(fixture("policy"), report);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 8.4", Status.APPLIED)),
                result.applicableExclusions());
        assertNull(result.deductible());
        cited(result, POLICY, 18);
        cited(result, CLAIM, 6);
    }

    @Test
    void expiredThirdPartyPolicyCannotWaiveDeductible() throws Exception {
        String report = fixture("queue").replace("Third party insured: Yes",
                "Third party: Yes - identified, insured with Acme, but the policy expired "
                        + "before the accident and the driver had no other insurance.");
        var result = assess(fixture("policy"), report);
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals(new Money(new BigDecimal("375.50"), "EUR"), result.deductible());
        assertFalse(result.requiresReview());
        cited(result, CLAIM, 9);
        cited(result, POLICY, 6, 22, 23);
    }

    @Test
    void historicalInsuranceWithUnknownValidityNeedsWaiverReview() throws Exception {
        String report = fixture("queue").replace("Third party insured: Yes",
                "Third party: Yes - identified, insured with Acme, but I do not know "
                        + "if the policy was still active on the accident date.");
        var result = assess(fixture("policy"), report);
        assertEquals(COVERED, result.decision(), result.notes());
        assertNull(result.deductible());
        assertTrue(result.requiresReview());
        assertEquals(Confidence.LOW, result.confidence());
        cited(result, CLAIM, 9);
    }

    @Test
    void reportedPaidTransportNeedsReviewAndBothPhysicalLines() throws Exception {
        String claim = """
                Policy number: ORBIT/008
                Incident date: 2028-07-14
                Incident type: Collision
                Damage: Insured vehicle
                A witness alleged I was
                driving passengers for money.
                I had no written endorsement.
                No third party was involved.
                """;
        var result = assess(fixture("policy"), claim);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 8.4", Status.UNRESOLVED)), result.applicableExclusions());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        cited(result, CLAIM, 5, 6);
        assertTrue(result.notes().contains("lines 5–6"));
    }

    @Test
    void deliveryPermissionAndInsuranceAnswerDifferentQuestions() throws Exception {
        String policy = fixture("policy");
        String trip = """
                Policy number: ORBIT/008
                Incident date: 2028-08-03
                Incident type: Collision
                Damage: Insured vehicle
                I charge clients a delivery fee.
                I was bringing a painting to a customer.
                I was not at fault.
                Third party identified: Yes
                Third party insured: Unknown
                """;
        var open = assess(policy, trip);
        assertEquals(UNCERTAIN, open.decision());
        assertEquals(List.of(new Exclusion("Article 8.4", Status.UNRESOLVED)), open.applicableExclusions());
        assertTrue(open.requiresReview());
        assertNull(open.deductible());
        cited(open, CLAIM, 5, 6);
        cited(open, POLICY, 18);

        var permit = assess(policy, trip + "My insurer issued me a written endorsement for deliveries dated 2028-05-01.");
        assertEquals(COVERED, permit.decision(), permit.notes());
        assertTrue(permit.applicableExclusions().isEmpty());
        assertTrue(permit.requiresReview());
        assertTrue(permit.notes().contains("third-party insurance"));
        assertNull(permit.deductible());
        cited(permit, CLAIM, 5, 6, 9, 10);
    }
}
