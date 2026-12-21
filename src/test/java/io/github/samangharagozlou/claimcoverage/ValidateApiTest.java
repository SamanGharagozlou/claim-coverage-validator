package io.github.samangharagozlou.claimcoverage;

import io.github.samangharagozlou.claimcoverage.llm.FakeClaimAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static io.github.samangharagozlou.claimcoverage.llm.AnalyzerException.Kind.*;
import static io.github.samangharagozlou.claimcoverage.llm.FakeClaimAnalyzer.fixture;
import static org.junit.jupiter.api.Assertions.*;

/** End-to-end REST tests: real HTTP, real controller, real decision rules, fake model. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(FakeModelConfig.class)
class ValidateApiTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final String POLICY = fixture("synthetic-policy.txt");
    private static final String CLAIM = fixture("synthetic-claim-covered.txt");
    private static final String COVERED = fixture("synthetic-analysis-covered.json");
    private static final String UNCLEAR = COVERED.replace(
            "any speed contest.\", \"status\": \"DOES_NOT_APPLY\"", "any speed contest.\", \"status\": \"UNCLEAR\"");
    private static final String EXCLUDED = COVERED.replace(
            "not deliberately by the insured.\", \"status\": \"DOES_NOT_APPLY\"",
            "not deliberately by the insured.\", \"status\": \"APPLIES\"");

    private static final String NO_DOUBT = challenge("NONE", "");
    private static final String STRONG_DOUBT = challenge("STRONG", "a reversing delivery van hit the left side");

    private static String challenge(String strength43, String quote43) {
        return """
                {"challenges": [
                  {"article": "4.1", "argument": "No sign of intent.", "policy_quote": "Article 4.1 - Damage caused deliberately by the insured", "claim_quote": "", "strength": "NONE"},
                  {"article": "4.2", "argument": "No alcohol mentioned.", "policy_quote": "Article 4.2 - Driving with a blood alcohol level above 0.2", "claim_quote": "", "strength": "NONE"},
                  {"article": "4.3", "argument": "Test argument.", "policy_quote": "Article 4.3 - Use of the car in organised speed contests", "claim_quote": "%s", "strength": "%s"}
                ]}""".formatted(quote43, strength43);
    }

    @LocalServerPort int port;
    @Autowired FakeClaimAnalyzer model;

    @BeforeEach
    void reset() {
        model.reset();
        model.alwaysChallengeJson(NO_DOUBT);
        assertNotEquals(COVERED, UNCLEAR);
        assertNotEquals(COVERED, EXCLUDED);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/" + path))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String store(String path, String text) throws Exception {
        var response = post(path, JSON.writeValueAsString(Map.of("text", text)));
        assertEquals(201, response.statusCode(), response.body());
        String field = path.equals("policies") ? "policy_id" : "claim_id";
        return JSON.readTree(response.body()).get(field).asString();
    }

    private HttpResponse<String> validate(String policyId, String claimId) throws Exception {
        return post("validate", JSON.writeValueAsString(Map.of("policy_id", policyId, "claim_id", claimId)));
    }

    private JsonNode validateOk(String policyText, String claimText) throws Exception {
        var response = validate(store("policies", policyText), store("claims", claimText));
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    @Test
    void coveredClaimReturnsTheFullContract() throws Exception {
        model.alwaysJson(COVERED);
        JsonNode v = validateOk(POLICY, CLAIM);

        assertEquals("COVERED", v.get("decision").asString());
        assertEquals("2.2", v.get("applicable_coverage").get(0).get("article").asString());
        assertTrue(v.get("applicable_exclusions").isArray());
        assertEquals(0, v.get("applicable_exclusions").size());
        assertEquals(0, v.get("deductible").get("amount").decimalValue().signum());
        assertEquals("EUR", v.get("deductible").get("currency").asString());
        assertTrue(v.get("evidence").size() > 0);
        assertTrue(v.get("evidence").get(0).has("document_id"));
        assertEquals("HIGH", v.get("confidence").asString());
        assertTrue(v.get("notes").isArray());
        assertFalse(v.get("requires_review").asBoolean());
        assertEquals(2, v.get("trace").get("model_runs").asInt(), "a payout is checked by a second call");
        assertEquals("PASSED", v.get("trace").get("payout_check").asString());
        assertEquals(1, model.calls().size());
        assertEquals(1, model.challengeCalls().size());
        assertTrue(model.calls().get(0).claimText().contains("delivery van"));
    }

    @Test
    void uncertainIsAFirstClassAnswerNotAnError() throws Exception {
        model.alwaysJson(UNCLEAR);
        JsonNode v = validateOk(POLICY, CLAIM);

        assertEquals("UNCERTAIN", v.get("decision").asString());
        assertTrue(v.get("requires_review").asBoolean());
        assertEquals("LOW", v.get("confidence").asString());
        assertEquals("4.3", v.get("applicable_exclusions").get(0).get("article").asString());
        assertEquals("UNCLEAR", v.get("applicable_exclusions").get(0).get("status").asString());
        assertTrue(v.get("notes").get(0).asString().contains("4.3"));
        assertTrue(v.get("deductible").isNull());
    }

    @Test
    void excludedClaimIsNotCovered() throws Exception {
        model.alwaysJson(EXCLUDED);
        JsonNode v = validateOk(POLICY, CLAIM);

        assertEquals("NOT_COVERED", v.get("decision").asString());
        assertEquals("4.1", v.get("applicable_exclusions").get(0).get("article").asString());
        assertEquals(1, model.calls().size());
        assertEquals(0, model.challengeCalls().size(), "a denial needs no payout check");
    }

    @Test
    void strongDoubtBeforePayoutGivesUncertain() throws Exception {
        model.alwaysJson(COVERED);
        model.alwaysChallengeJson(STRONG_DOUBT);
        JsonNode v = validateOk(POLICY, CLAIM);

        assertEquals("UNCERTAIN", v.get("decision").asString());
        assertEquals("RAISED_DOUBT", v.get("trace").get("payout_check").asString());
        assertEquals("4.3", v.get("applicable_exclusions").get(0).get("article").asString());
        assertTrue(v.get("requires_review").asBoolean());
    }

    @Test
    void invalidModelOutputTwiceGivesUncertain() throws Exception {
        model.thenFail(INVALID).thenFail(INVALID);
        JsonNode v = validateOk(POLICY, CLAIM);
        assertEquals("UNCERTAIN", v.get("decision").asString());
        assertTrue(v.get("requires_review").asBoolean());
    }

    @Test
    void modelOutageIs503AndNeverADecision() throws Exception {
        model.thenFail(UNAVAILABLE);
        var response = validate(store("policies", POLICY), store("claims", CLAIM));
        assertEquals(503, response.statusCode());
        assertEquals("MODEL_UNAVAILABLE", JSON.readTree(response.body()).get("code").asString());
        assertFalse(response.body().contains("decision"));
    }

    @Test
    void rejectedModelRequestIs502() throws Exception {
        model.thenFail(REJECTED);
        assertEquals(502, validate(store("policies", POLICY), store("claims", CLAIM)).statusCode());
    }

    @Test
    void differentPolicyNumberIs422WithoutCallingTheModel() throws Exception {
        String otherClaim = CLAIM.replace("TM-2025-0001", "TM-2025-0999");
        var response = validate(store("policies", POLICY), store("claims", otherClaim));
        assertEquals(422, response.statusCode());
        assertEquals("POLICY_MISMATCH", JSON.readTree(response.body()).get("code").asString());
        assertEquals(0, model.calls().size());
    }

    @Test
    void unknownOrSwappedIdsAre404() throws Exception {
        String policyId = store("policies", POLICY);
        String claimId = store("claims", CLAIM);
        assertEquals(404, validate("no-such-id", claimId).statusCode());
        assertEquals(404, validate(policyId, "no-such-id").statusCode());
        assertEquals(404, validate(claimId, policyId).statusCode(), "a claim id is not a policy id");
        assertEquals(0, model.calls().size());
    }

    @Test
    void badRequestsAre400() throws Exception {
        assertEquals(400, post("policies", "{}").statusCode());
        assertEquals(400, post("policies", "{\"text\": \"   \"}").statusCode());
        assertEquals(400, post("claims", "{\"text\": 42}").statusCode());
        assertEquals(400, post("claims", "not json").statusCode());
        assertEquals(400, post("validate", "{\"policy_id\": \"x\"}").statusCode());
        assertEquals(400, post("validate", "{\"policy_id\": \"x\", \"claim_id\": \"y\", \"extra\": 1}").statusCode());
    }

    @Test
    void errorBodiesNeverEchoDocumentText() throws Exception {
        model.thenFail(UNAVAILABLE);
        var response = validate(store("policies", POLICY), store("claims", CLAIM));
        assertFalse(response.body().contains("Sam Example"));
        assertFalse(response.body().contains("delivery van"));
    }

    @Test
    void webPageIsServedAtTheRoot() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).GET().build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("Claim Coverage Validator"));
    }

    @Test
    void storeAndValidateReturnIds() throws Exception {
        String policyId = store("policies", POLICY);
        String claimId = store("claims", CLAIM);
        assertNotEquals(policyId, claimId);
        assertTrue(policyId.matches("[0-9a-f-]{36}"));
    }
}
