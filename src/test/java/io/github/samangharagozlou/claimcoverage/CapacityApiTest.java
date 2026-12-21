package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import io.github.samangharagozlou.claimcoverage.llm.FakeClaimAnalyzer;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "coverage.max-request-bytes=512", "coverage.max-document-bytes=256",
        "coverage.max-documents=2", "coverage.max-stored-bytes=512"
})
@Import(FakeModelConfig.class)
class CapacityApiTest {
    @Autowired FakeClaimAnalyzer model;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    @LocalServerPort int port;

    private String post(String path, String json, boolean chunked, int expected) throws Exception {
        byte[] bytes = json.getBytes(UTF_8);
        var body = chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                : HttpRequest.BodyPublishers.ofByteArray(bytes);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/" + path))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(10)).POST(body).build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        return response.body();
    }

    @Test
    void rejectsOversizeBodiesOnEveryEndpointWithAndWithoutContentLength() throws Exception {
        String marker = "private-marker";
        String json = JSON.writeValueAsString(Map.of("text", marker));
        String oversized = json + " ".repeat(513 - json.length());
        for (String endpoint : new String[]{"policies", "claims", "validate"}) {
            for (boolean chunked : new boolean[]{true, false}) {
                String error = post(endpoint, oversized, chunked, 413);
                assertEquals("SIZE_LIMIT", JSON.readTree(error).get("code").asString());
                assertFalse(error.contains(marker));
            }
        }
    }

    @Test
    void rejectsOversizeDecodedTextEvenWhenJsonFits() throws Exception {
        String json = JSON.writeValueAsString(Map.of("text", "a".repeat(254) + "€"));
        String error = post("claims", json, false, 413);
        assertEquals("SIZE_LIMIT", JSON.readTree(error).get("code").asString());
    }

    @Test
    void aFullStoreRejectsNewUploadsButStillValidatesTheOriginalPair() throws Exception {
        String policy = """
                Policy number: BAY-331
                Coverage period: 2031-01-01 to 2031-12-31
                Standard deductible: EUR 247.35
                Article 3.2: Collision damage to the insured vehicle is covered.
                """;
        String claim = """
                Policy number: BAY-331
                Incident date: 2031-08-03
                Incident type: Collision
                Damage: Insured vehicle
                Driver: Policyholder
                """;
        String json = JSON.writeValueAsString(Map.of("text", policy));
        String exact = json + " ".repeat(512 - json.getBytes(UTF_8).length);
        String pid = JSON.readTree(post("policies", exact, true, 201)).get("policy_id").asString();
        String cid = JSON.readTree(post("claims", JSON.writeValueAsString(Map.of("text", claim)), false, 201))
                .get("claim_id").asString();
        for (String endpoint : new String[]{"policies", "claims"}) {
            String error = post(endpoint, "{\"text\":\"private-marker\"}", false, 503);
            assertEquals("STORAGE_FULL", JSON.readTree(error).get("code").asString());
            assertFalse(error.contains("private-marker"));
        }
        String pair = JSON.writeValueAsString(Map.of("policy_id", pid, "claim_id", cid));
        // The fake's quotes do not match these documents, so the honest answer is UNCERTAIN.
        model.alwaysJson(FakeClaimAnalyzer.fixture("synthetic-analysis-covered.json"));
        assertEquals("UNCERTAIN", JSON.readTree(post("validate", pair, false, 200)).get("decision").asString());
    }
}
