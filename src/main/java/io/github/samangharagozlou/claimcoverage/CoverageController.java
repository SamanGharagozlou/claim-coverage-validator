package io.github.samangharagozlou.claimcoverage;

import io.github.samangharagozlou.claimcoverage.decision.CoverageDecider.Documents;
import io.github.samangharagozlou.claimcoverage.decision.PolicyMismatchException;
import io.github.samangharagozlou.claimcoverage.decision.PolicyReference;
import io.github.samangharagozlou.claimcoverage.decision.ValidationService;
import io.github.samangharagozlou.claimcoverage.decision.Verdict;
import io.github.samangharagozlou.claimcoverage.llm.AnalyzerException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static io.github.samangharagozlou.claimcoverage.DocumentStore.Source.CLAIM;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Source.POLICY;
import static org.springframework.http.HttpStatus.*;

@RestController
class CoverageController {
    private static final String NONBLANK = "(?s).*[^\\p{javaWhitespace}\\p{IsWhite_Space}].*";

    record Submission(@NotNull @Pattern(regexp = NONBLANK) String text) {}
    record Pair(@NotNull @Pattern(regexp = NONBLANK) String policyId,
                @NotNull @Pattern(regexp = NONBLANK) String claimId) {}

    private final DocumentStore documents;
    private final ValidationService validation;

    CoverageController(ValidationService validation,
                       @Value("${coverage.max-documents}") int maxDocuments,
                       @Value("${coverage.max-document-bytes}") int maxDocumentBytes,
                       @Value("${coverage.max-stored-bytes}") long maxStoredBytes) {
        this.documents = new DocumentStore(maxDocuments, maxDocumentBytes, maxStoredBytes);
        this.validation = validation;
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

    /** UNCERTAIN is a normal 200 answer with notes and requires_review=true, not an error. */
    @PostMapping("/validate")
    Verdict validate(@Valid @RequestBody Pair pair) {
        var policy = documents.find(pair.policyId(), POLICY)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Unknown policy_id."));
        var claim = documents.find(pair.claimId(), CLAIM)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Unknown claim_id."));
        if (PolicyReference.conflict(policy.text(), claim.text())) throw new PolicyMismatchException();
        return validation.validate(new Documents(policy.id(), policy.text(), claim.id(), claim.text()));
    }

    @ExceptionHandler(PolicyMismatchException.class)
    @ResponseStatus(UNPROCESSABLE_CONTENT)
    Map<String, String> policyMismatch(PolicyMismatchException error) {
        return Map.of("code", "POLICY_MISMATCH", "error", error.getMessage());
    }

    /** Model problems are reported honestly; never turned into a coverage decision. */
    @ExceptionHandler(AnalyzerException.class)
    ResponseEntity<Map<String, String>> modelFailed(AnalyzerException error) {
        HttpStatus status = switch (error.kind()) {
            case UNAVAILABLE -> SERVICE_UNAVAILABLE;
            case OVERSIZED -> CONTENT_TOO_LARGE;
            case REJECTED, INVALID -> BAD_GATEWAY;
        };
        return ResponseEntity.status(status).body(Map.of("code", "MODEL_" + error.kind().name(), "error", error.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> notFound(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode())
                .body(Map.of("code", "NOT_FOUND", "error", String.valueOf(error.getReason())));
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

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(BAD_REQUEST)
    Map<String, String> invalidRequest() {
        return Map.of("code", "BAD_REQUEST", "error", "Expected JSON with nonblank string fields.");
    }
}
