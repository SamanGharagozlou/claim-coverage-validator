package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CoverageApiTest {
    private static final String POLICY_TEXT = """
            Policy number: DEMO-MOTOR-7
            Coverage period: 2026-01-01 to 2026-12-31
            Deductible: EUR 300.00
            Article 7.1 - Collision damage to the insured vehicle is covered.
            Article 9.4 - Excluded if the policyholder was driving with BAC > 0.60.
            """;
    private static final String CLAIM_TEXT = """
            Policy number: DEMO-MOTOR-7
            Incident date: 2026-08-03
            Incident type: Collision
            Damage: Insured vehicle
            Driver: Policyholder
            Police observation: The policyholder's BAC was 0.80.
            """;
    private static final String AT_LIMIT = POLICY_TEXT.replace("0.60", "0.80");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void servesLocalEvidenceViewer() throws Exception {
        for (String file : List.of("review.html", "review.css", "review.js")) {
            var response = mvc.perform(get("/" + file)).andExpect(status().isOk()).andReturn().getResponse();
            assertArrayEquals(Files.readAllBytes(Path.of("src/main/resources/static", file)),
                    response.getContentAsByteArray());
        }
    }

    @Test
    void viewerUsesThePublishedSyntheticMotorExamples() throws Exception {
        var response = mvc.perform(get("/review-examples.json")).andExpect(status().isOk()).andReturn().getResponse();
        var examples = json.readTree(response.getContentAsByteArray());
        var names = List.of("policy", "queue", "bollard", "session", "mixed");
        assertEquals(names.size(), examples.size());
        for (String name : names) {
            assertEquals(Files.readString(Path.of("examples/motor", name + ".txt")), examples.get(name).asString());
        }
    }

    @Test
    void publishedExamplesMatchCompleteResponsesAndReplay() throws Exception {
        String text = Files.readString(Path.of("examples/policy.txt"));
        String claim = claim(Files.readString(Path.of("examples/claim.txt")));
        String original = policy(text);
        assertExample("not-covered", original, claim);
        String changed = policy(text.replace("0.60", "0.80"));
        assertNotEquals(original, changed);
        assertExample("covered", changed, claim);
        assertExample("not-covered", original, claim);
    }

    private void assertExample(String example, String policy, String claim) throws Exception {
        var expected = json.readTree(Files.readString(Path.of("examples", example + ".json")));
        for (var citation : expected.get("evidence")) {
            Source source = Source.valueOf(citation.get("source_type").asString());
            ((ObjectNode) citation).put("document_id", source == POLICY ? policy : claim);
        }
        assertEquals(expected, json.readTree(response(policy, claim)));
    }

    static Stream<Arguments> unresolvedReferences() {
        return Stream.of("0.60", "0.80").flatMap(threshold -> {
            Stream<Arguments> markers = Stream.of("-", "...", "_", "///", "N/A", "n/a", "UNKNOWN",
                    "UnKnOwN", " \tN/A\u00a0", "?", "").flatMap(marker -> Stream.of(
                    Arguments.of(threshold, marker, marker),
                    Arguments.of(threshold, marker, "007"),
                    Arguments.of(threshold, "007", marker)));
            return Stream.concat(markers, Stream.of(
                    Arguments.of(threshold, "-", "UNKNOWN"),
                    Arguments.of(threshold, null, "007"),
                    Arguments.of(threshold, "007", null),
                    Arguments.of(threshold, null, null),
                    Arguments.of(threshold, "A\nPolicy number: B", "007"),
                    Arguments.of(threshold, "007", "A\nPolicy number: B"),
                    Arguments.of(threshold, "007", "A\nPolicy number: ?")));
        });
    }

    @ParameterizedTest
    @MethodSource("unresolvedReferences")
    void unresolvedIdentityPreventsDecisionsAndMismatches(String threshold, String pRef, String cRef)
            throws Exception {
        String p = withReference(POLICY_TEXT.replace("0.60", threshold), pRef);
        String c = withReference(CLAIM_TEXT, cRef);
        String policy = policy(p);
        String claim = claim(c);
        var result = validate(policy, claim);
        assertUncertain(result, "provide one valid policy number");
        assertEquals(List.of(new Exclusion("Article 9.4", Status.UNRESOLVED)), result.applicableExclusions());
        assertEquals(!"007".equals(pRef), result.notes().contains("policy document"));
        assertEquals(!"007".equals(cRef), result.notes().contains("claim document"));
        checkQuotes(result, policy, p, claim, c);
        for (Source source : Source.values()) {
            String text = source == POLICY ? p : c;
            assertEquals(text.lines().filter(line -> line.startsWith("Policy number:")).toList(),
                    result.evidence().stream().filter(e -> e.sourceType() == source && e.field().equals("policy number"))
                            .map(Evidence::quote).toList());
        }
    }

    private String withReference(String document, String reference) {
        return reference == null ? document.substring(document.indexOf('\n') + 1)
                : document.replace("DEMO-MOTOR-7", reference);
    }

    @ParameterizedTest
    @CsvSource({"007, 7", "UNKNOWN-1, unknown-1", "AB/12.3, ab/12.3", "A, a"})
    void meaningfulReferencesRemainExact(String reference, String different) throws Exception {
        String c = claim(withReference(CLAIM_TEXT, reference));
        assertEquals(COVERED, validate(policy(withReference(AT_LIMIT, reference)), c).decision());
        assertEquals(NOT_COVERED, validate(policy(withReference(POLICY_TEXT, reference)), c).decision());
        pair(policy(withReference(POLICY_TEXT, different)), c).andExpect(status().is(422));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \t\r\n", "\u001c", "\u00a0", "\u202f", "\u0085", "\t\u00a0\u202f\u0085 "})
    void rejectsBlankTextAndIdsBeforeLookup(String blank) throws Exception {
        var body = json.createObjectNode().put("text", blank);
        var badPolicy = json.createObjectNode().put("policy_id", blank).put("claim_id", "unknown");
        var badClaim = json.createObjectNode().put("policy_id", "unknown").put("claim_id", blank);
        assertAll(
                () -> postJson("/policies", body).andExpect(status().isBadRequest()),
                () -> postJson("/claims", body).andExpect(status().isBadRequest()),
                () -> postJson("/validate", badPolicy).andExpect(status().isBadRequest()),
                () -> postJson("/validate", badClaim).andExpect(status().isBadRequest()));
    }

    @Test
    void retainsUnicodeSpacingInNonblankDocuments() throws Exception {
        String p = AT_LIMIT.replace(": ", "\u00a0:\u202f");
        String c = CLAIM_TEXT.replace(": ", "\u202f:\u00a0");
        String policy = policy(p);
        String claim = claim(c);
        var result = validate(policy, claim);
        assertEquals(COVERED, result.decision());
        assertEquals(11, result.evidence().size());
        checkQuotes(result, policy, p, claim, c);
    }

    @ParameterizedTest
    @CsvSource({"0.60, NOT_COVERED", "0.80, COVERED"})
    void conflictingThirdPartyReadingsAreContextOnly(String threshold, Decision expected) throws Exception {
        String c = CLAIM_TEXT + """
                Police observation: The third party's BAC was 0.95.
                Police observation: The third party's BAC was 0.10.
                """;
        var result = validate(policy(POLICY_TEXT.replace("0.60", threshold)), claim(c));
        assertEquals(expected, result.decision());
        assertFalse(result.requiresReview());
        assertEquals(Confidence.HIGH, result.confidence());
        assertEquals(List.of(7, 8), result.evidence().stream()
                .filter(e -> e.field().equals("third-party BAC")).map(Evidence::line).toList());
        assertEquals(List.of(6), result.evidence().stream()
                .filter(e -> e.field().equals("policyholder BAC")).map(Evidence::line).toList());
    }

    @Test
    void policySwapReusesClaimAndPreservesOriginalDecisionAndCitations() throws Exception {
        String policy = policy(POLICY_TEXT);
        String claim = claim(CLAIM_TEXT);
        assertNotEquals(policy, claim);
        Assessment original = validate(policy, claim);
        assertEquals(NOT_COVERED, original.decision());
        assertNull(original.deductible());
        assertEquals("Article 7.1", original.applicableCoverage());
        assertEquals(List.of(new Exclusion("Article 9.4", Status.APPLIED)), original.applicableExclusions());
        assertFalse(original.requiresReview());
        assertEquals(11, original.evidence().size());
        checkQuotes(original, policy, POLICY_TEXT, claim, CLAIM_TEXT);
        assertTrue(original.evidence().contains(new Evidence(policy, POLICY, "Article 9.4",
                POLICY_TEXT.lines().toList().get(4), 5)));
        assertTrue(original.evidence().contains(new Evidence(claim, CLAIM, "policyholder BAC",
                CLAIM_TEXT.lines().toList().get(5), 6)));

        String changed = policy(AT_LIMIT);
        assertNotEquals(policy, changed);
        Assessment covered = validate(changed, claim);
        assertEquals(COVERED, covered.decision());
        assertEquals(new Money(new BigDecimal("300.00"), "EUR"), covered.deductible());
        assertTrue(covered.applicableExclusions().isEmpty());
        checkQuotes(covered, changed, AT_LIMIT, claim, CLAIM_TEXT);
        assertEquals(NOT_COVERED, validate(changed, claim(CLAIM_TEXT.replace("0.80", "0.81"))).decision());
        assertEquals(original, validate(policy, claim));
    }

    @Test
    void deductibleChangeOnlyAffectsMoneyAndCorrespondingEvidence() throws Exception {
        String claim = claim(CLAIM_TEXT);
        var before = validate(policy(AT_LIMIT), claim);
        String revised = AT_LIMIT.replace("300.00", "162.35");
        String policy = policy(revised);
        var after = validate(policy, claim);
        checkQuotes(after, policy, revised, claim, CLAIM_TEXT);
        assertEquals(new Money(new BigDecimal("162.35"), "EUR"), after.deductible());
        assertEquals(new Assessment(before.decision(), before.applicableCoverage(), before.applicableExclusions(),
                after.deductible(), after.evidence(), before.confidence(), before.notes(), before.requiresReview()), after);
        assertEquals(before.evidence().stream().map(e -> new Evidence(e.sourceType() == POLICY ? policy : claim,
                e.sourceType(), e.field(), e.quote().replace("300.00", "162.35"), e.line())).toList(), after.evidence());
    }

    @Test
    void parsesChangedIdentifiersOperatorSpacingAndLineEndings() throws Exception {
        String p = "\n" + AT_LIMIT.replace("DEMO-MOTOR-7", "XZ/83").replace("7.1", "25.6")
                .replace("9.4", "11").replace(" > ", ">=").replace(" - ", "\t-\t")
                .replace("\n", "   \r\n");
        String c = CLAIM_TEXT.replace("DEMO-MOTOR-7", "XZ/83").replace(": ", " :\t");
        String policy = policy(p);
        String claim = claim(c);
        var result = validate(policy, claim);
        assertEquals(NOT_COVERED, result.decision());
        assertEquals("Article 25.6", result.applicableCoverage());
        assertEquals(List.of(new Exclusion("Article 11", Status.APPLIED)), result.applicableExclusions());
        checkQuotes(result, policy, p, claim, c);
    }

    @Test
    void missingActorEvidenceCannotBeReplacedByAnotherPersonsBac() throws Exception {
        var thirdParty = CLAIM_TEXT.replace("The policyholder's", "The third party's");
        var result = validate(policy(POLICY_TEXT), claim(thirdParty));
        assertUncertain(result, "missing policyholder BAC");
        assertEquals(List.of(new Exclusion("Article 9.4", Status.UNRESOLVED)), result.applicableExclusions());
        String both = CLAIM_TEXT.replace("0.80", "0.10") + thirdParty.lines().toList().get(5);
        assertEquals(COVERED, validate(policy(POLICY_TEXT), claim(both)).decision());
    }

    @Test
    void conflictingMeasurementsRetainBothCitations() throws Exception {
        var result = validate(policy(POLICY_TEXT),
                claim(CLAIM_TEXT + "Police observation: The policyholder's BAC was 0.12."));
        assertUncertain(result, "conflicting policyholder BAC");
        assertFalse(result.notes().contains("missing policyholder BAC"));
        assertEquals(List.of(6, 7), result.evidence().stream()
                .filter(e -> e.field().equals("policyholder BAC")).map(Evidence::line).toList());
    }

    @Test
    void requiresTheMeasuredPolicyholderToBeTheDriver() throws Exception {
        String claim = claim(CLAIM_TEXT.replace("Driver: Policyholder", "Driver: Third party"));
        var result = validate(policy(POLICY_TEXT), claim);
        assertUncertain(result, "unsupported CLAIM line 5");
        assertEquals(Status.UNRESOLVED, result.applicableExclusions().getFirst().status());
    }

    @Test
    void doesNotInferAnExclusionFromKeywordsOrUnsupportedComparisons() throws Exception {
        String claim = claim(CLAIM_TEXT);
        for (String replacement : List.of("not driving with BAC >", "driving with BAC <")) {
            var result = validate(policy(POLICY_TEXT.replace("driving with BAC >", replacement)), claim);
            assertUncertain(result, "unsupported POLICY line 5");
            assertTrue(result.applicableExclusions().isEmpty());
        }
    }

    @Test
    void reportsPolicyContradictionsAlongsideUnsupportedTerms() throws Exception {
        String text = AT_LIMIT.replace("2026-01-01", "2027-01-01").replace("9.4", "7.1")
                + "Article 10 - Deductible waived.";
        var result = validate(policy(text), claim(CLAIM_TEXT));
        assertUncertain(result, "unsupported POLICY line 6");
        assertTrue(result.notes().contains("reversed coverage period"));
        assertTrue(result.notes().contains("duplicate article number"));
    }

    @Test
    void periodIsReadFromPolicyAndInvalidRangesRequireReview() throws Exception {
        String claim = claim(CLAIM_TEXT);
        var outside = validate(policy(AT_LIMIT.replace("2026-01-01", "2026-08-04")), claim);
        assertEquals(NOT_COVERED, outside.decision());
        assertNull(outside.deductible());
        assertTrue(outside.applicableExclusions().isEmpty());
        var reversed = validate(policy(AT_LIMIT.replace("2026-01-01", "2027-01-01")), claim);
        assertUncertain(reversed, "reversed coverage period");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Article 8 - Excluded on Sundays.", "Article 9 - Deductible waived.",
            "Article 12 - Unless the vehicle was parked.", "Deductible: EUR 0.00"})
    void unsupportedOrConflictingTermsPreventApproval(String term) throws Exception {
        var result = validate(policy(AT_LIMIT + term), claim(CLAIM_TEXT));
        assertUncertain(result, term.startsWith("Article") ? "unsupported POLICY line 6" : "conflicting deductible");
    }

    @ParameterizedTest
    @CsvSource({"2025-12-31, NOT_COVERED", "2026-01-01, COVERED", "2026-12-31, COVERED",
            "2027-01-01, NOT_COVERED", "2026-02-30, UNCERTAIN"})
    void checksDatesThroughApi(String date, Decision expected) throws Exception {
        var assessment = validate(policy(AT_LIMIT), claim(CLAIM_TEXT.replace("2026-08-03", date)));
        assertEquals(expected, assessment.decision());
        assertTrue(assessment.applicableExclusions().stream().noneMatch(e -> e.status() == Status.APPLIED));
    }

    @Test
    void serializesAllKeysEvenWithoutGrantOrDeductible() throws Exception {
        String policy = policy(POLICY_TEXT.replace("is covered", "may be covered"));
        var tree = json.readTree(response(policy, claim(CLAIM_TEXT)));
        assertEquals(Set.of("decision", "applicable_coverage", "applicable_exclusions", "deductible",
                "evidence", "confidence", "notes", "requires_review"), Set.copyOf(tree.propertyNames()));
        assertTrue(tree.get("applicable_coverage").isNull());
        assertTrue(tree.get("deductible").isNull());
        assertTrue(tree.get("applicable_exclusions").isArray());
        assertTrue(tree.get("requires_review").isBoolean());
        assertEquals("UNCERTAIN", tree.get("decision").asString());
        assertEquals(Set.of(COVERED, NOT_COVERED, PARTIAL, UNCERTAIN), Set.of(Decision.values()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"text\":null}", "{\"text\":\"  \"}", "{\"text\":25}",
            "{\"text\":false}", "{\"text\":\"PRIVATE\",", "{\"text\":\"PRIVATE\",\"text\":\"x\"}"})
    void rejectsMalformedDocumentsWithoutEchoingText(String body) throws Exception {
        for (String endpoint : List.of("/claims", "/policies")) {
            var result = mvc.perform(post(endpoint).contentType(APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFalse(result.getResponse().getContentAsString().contains("PRIVATE"));
        }
    }

    @Test
    void distinguishesInvalidUnknownAndMismatchedPairs() throws Exception {
        String p = policy(POLICY_TEXT);
        String c = claim(CLAIM_TEXT);
        postJson("/validate", Map.of("claim_id", c)).andExpect(status().isBadRequest());
        pair(p, " ").andExpect(status().isBadRequest());
        pair("unknown", c).andExpect(status().isNotFound());
        pair(p, "unknown").andExpect(status().isNotFound());
        pair(c, p).andExpect(status().isNotFound());
        pair(p, claim(CLAIM_TEXT.replace("DEMO-MOTOR-7", "OTHER"))).andExpect(status().is(422));
        assertUncertain(validate(p, claim(CLAIM_TEXT + "Policy number: OTHER")), "conflicting policy number");
    }

    private void checkQuotes(Assessment result, String policy, String p, String claim, String c) {
        for (Evidence citation : result.evidence()) {
            boolean isPolicy = citation.sourceType() == POLICY;
            assertEquals(isPolicy ? policy : claim, citation.documentId());
            assertEquals((isPolicy ? p : c).lines().toList().get(citation.line() - 1), citation.quote());
        }
    }

    private void assertUncertain(Assessment result, String reason) {
        assertEquals(UNCERTAIN, result.decision());
        assertEquals(Confidence.LOW, result.confidence());
        assertNull(result.deductible());
        assertTrue(result.requiresReview());
        assertTrue(result.notes().contains(reason), result.notes());
    }

    private ResultActions postJson(String path, Object fields) throws Exception {
        return mvc.perform(post(path).contentType(APPLICATION_JSON).content(json.writeValueAsBytes(fields)));
    }

    private String policy(String text) throws Exception {
        return upload("/policies", "policy_id", text);
    }

    private String claim(String text) throws Exception {
        return upload("/claims", "claim_id", text);
    }

    private String upload(String path, String key, String text) throws Exception {
        var body = postJson(path, Map.of("text", text)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(body).get(key).asString();
        assertFalse(id.isBlank() || text.contains(id));
        return id;
    }

    private ResultActions pair(String policy, String claim) throws Exception {
        return postJson("/validate", Map.of("policy_id", policy, "claim_id", claim));
    }

    private String response(String policy, String claim) throws Exception {
        return pair(policy, claim).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private Assessment validate(String policy, String claim) throws Exception {
        return json.readValue(response(policy, claim), Assessment.class);
    }
}
