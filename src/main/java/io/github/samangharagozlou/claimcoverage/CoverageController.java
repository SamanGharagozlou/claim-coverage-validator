package io.github.samangharagozlou.claimcoverage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static org.springframework.http.HttpStatus.*;

@RestController
class CoverageController {
    private static final String NONBLANK = "(?s).*[^\\p{javaWhitespace}\\p{IsWhite_Space}].*";

    record Submission(@NotNull @Pattern(regexp = NONBLANK) String text) {}
    record Pair(@NotNull @Pattern(regexp = NONBLANK) String policyId,
                @NotNull @Pattern(regexp = NONBLANK) String claimId) {}

    private final DocumentStore documents;
    private final DocumentParser parser = new DocumentParser();
    private final CoverageRules rules = new CoverageRules();
    private final ClaimReview review;

    CoverageController(ClaimReview review,
                       @Value("${coverage.max-documents}") int maxDocuments,
                       @Value("${coverage.max-document-bytes}") int maxDocumentBytes,
                       @Value("${coverage.max-stored-bytes}") long maxStoredBytes) {
        this.documents = new DocumentStore(maxDocuments, maxDocumentBytes, maxStoredBytes);
        this.review = review;
    }

    @PostMapping("/policies")
    @ResponseStatus(CREATED)
    Map<String, String> policy(@Valid @RequestBody Submission submission) {
        return Map.of("policy_id", documents.save(POLICY, submission.text()));
    }

    @PostMapping("/claims")
    @ResponseStatus(CREATED)
    Map<String, String> claim(@Valid @RequestBody Submission submission) {
        return Map.of("claim_id", documents.save(CLAIM, submission.text()));
    }

    @PostMapping("/validate")
    Assessment validate(@Valid @RequestBody Pair pair) {
        var policy = parser.policy(documents.find(pair.policyId(), POLICY)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND)));
        var original = documents.find(pair.claimId(), CLAIM)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        var claim = parser.claim(original);
        if (CoverageRules.referencesConflict(policy, claim)) {
            throw new ResponseStatusException(UNPROCESSABLE_CONTENT);
        }
        return review.apply(original, policy, claim, rules.assess(policy, claim));
    }

    @ExceptionHandler({RequestSizeLimit.TooLarge.class, DocumentStore.TooLarge.class})
    @ResponseStatus(CONTENT_TOO_LARGE)
    Map<String, String> tooLarge() {
        return Map.of("code", "SIZE_LIMIT", "error", "Request or document exceeds the configured size limit.");
    }

    @ExceptionHandler(DocumentStore.Full.class)
    @ResponseStatus(SERVICE_UNAVAILABLE)
    Map<String, String> storageFull() {
        return Map.of("code", "STORAGE_FULL", "error", "Document storage is full. Existing IDs remain available.");
    }

    @ExceptionHandler(ReviewFailure.class)
    ResponseEntity<Map<String, String>> reviewFailed(ReviewFailure error) {
        return ResponseEntity.status(error.status()).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(BAD_REQUEST)
    Map<String, String> invalidRequest() {
        return Map.of("error", "Expected JSON with nonblank string fields.");
    }
}
