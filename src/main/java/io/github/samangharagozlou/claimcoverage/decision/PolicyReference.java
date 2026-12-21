package io.github.samangharagozlou.claimcoverage.decision;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Cheap check before any model call: if both documents carry a clearly labelled policy number
 * and the numbers differ, the pair is rejected (HTTP 422) without sending data to the model.
 * If either label is missing, nothing is decided here; the model-based check still runs.
 */
public final class PolicyReference {
    private static final Pattern LABELLED = Pattern.compile(
            "(?im)^\\s*(?:policy\\s*(?:number|no\\.?)|polisnummer)\\s*[:#]?\\s*([A-Z0-9][A-Z0-9/-]{2,})\\s*$");

    private PolicyReference() {}

    public static Optional<String> find(String text) {
        var matcher = LABELLED.matcher(text);
        return matcher.find() ? Optional.of(matcher.group(1).toUpperCase(Locale.ROOT)) : Optional.empty();
    }

    public static boolean conflict(String policyText, String claimText) {
        var policy = find(policyText);
        var claim = find(claimText);
        return policy.isPresent() && claim.isPresent() && !policy.get().equals(claim.get());
    }
}
