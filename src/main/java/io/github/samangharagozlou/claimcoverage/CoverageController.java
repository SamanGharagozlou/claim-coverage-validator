package io.github.samangharagozlou.claimcoverage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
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

    private final DocumentStore documents = new DocumentStore();
    private final DocumentParser parser = new DocumentParser();
    private final CoverageRules rules = new CoverageRules();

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
        var claim = parser.claim(documents.find(pair.claimId(), CLAIM)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND)));
        if (CoverageRules.referencesConflict(policy, claim)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        }
        return rules.assess(policy, claim);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(BAD_REQUEST)
    Map<String, String> invalidRequest() {
        return Map.of("error", "Expected JSON with nonblank string fields.");
    }
}
