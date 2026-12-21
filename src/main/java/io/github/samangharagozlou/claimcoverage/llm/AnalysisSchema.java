package io.github.samangharagozlou.claimcoverage.llm;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON schema for structured output. Field names match {@link ClaimAnalysis} in snake_case.
 * Every field is required and no extra fields are allowed, so the model cannot skip a field.
 * Inside each object, "reason" comes before "status" so the model explains before it decides.
 */
public final class AnalysisSchema {
    private AnalysisSchema() {}

    public static Map<String, Object> schema() {
        var quoted = object(
                "value", text("The value, normalised as described, or empty if not stated."),
                "quote", text("Exact text copied from the document, or empty if not stated."));
        var policy = object(
                "policy_number", quoted,
                "period", object(
                        "start", text("Coverage start as YYYY-MM-DD, or empty."),
                        "end", text("Coverage end as YYYY-MM-DD, or empty."),
                        "quote", text("Exact policy text stating the period.")),
                "deductible", object(
                        "amount", text("Standard deductible as a plain decimal, for example 250.00, or empty."),
                        "currency", text("ISO currency code, for example EUR, or empty."),
                        "quote", text("Exact policy text stating the deductible.")),
                "waiver_condition", text("Exact policy text of any condition that waives the deductible, or empty."));
        var claim = object(
                "policy_number", quoted,
                "incident_date", object(
                        "value", text("Incident date as YYYY-MM-DD, or empty if not stated."),
                        "quote", text("Exact claim text stating the date.")));
        var clause = object(
                "article", text("Article identifier exactly as written in the policy, for example 5.2."),
                "reason", text("One or two sentences: why this status, based only on the two documents."),
                "status", choices(ClaimAnalysis.Status.values()),
                "policy_quote", text("Exact policy text of this clause."),
                "claim_quote", text("Exact claim text that supports the status, or empty if the claim says nothing relevant."));
        var threshold = object(
                "article", text("Article that contains the numeric limit."),
                "measure", text("What is measured, for example blood alcohol concentration."),
                "operator", choices(ClaimAnalysis.Operator.values()),
                "limit", text("The limit as a plain decimal, for example 0.5."),
                "policy_quote", text("Exact policy text that states the limit."),
                "observed", text("The measured value in the claim as a plain decimal, or empty if no number is stated."),
                "subject", choices(ClaimAnalysis.Subject.values()),
                "same_unit", choices(ClaimAnalysis.Answer.values()),
                "claim_quote", text("Exact claim text that states the measured value, or empty."));
        var waiver = object(
                "not_at_fault", choices(ClaimAnalysis.Answer.values()),
                "third_party_identified", choices(ClaimAnalysis.Answer.values()),
                "third_party_insured", choices(ClaimAnalysis.Answer.values()),
                "claim_quotes", array(text("Exact claim text supporting the three answers.")));
        var loss = object(
                "item", text("A damaged item or a loss type named in the claim."),
                "reason", text("One sentence: why this status."),
                "status", choices(ClaimAnalysis.LossStatus.values()),
                "claim_quote", text("Exact claim text naming the item."));
        return object(
                "policy", policy,
                "claim", claim,
                "coverages", array(clause),
                "exclusions", array(clause),
                "thresholds", array(threshold),
                "waiver", waiver,
                "loss_items", array(loss));
    }

    /** Schema for the adversarial payout check. "argument" comes before "strength". */
    public static Map<String, Object> challengeSchema() {
        var item = object(
                "article", text("Exclusion article identifier exactly as written in the policy."),
                "argument", text("The strongest reasonable reading under which the clause applies, or why there is none."),
                "policy_quote", text("Exact policy text of the clause."),
                "claim_quote", text("Exact claim text the argument rests on, or empty."),
                "strength", choices(Challenge.Strength.values()));
        return object("challenges", array(item));
    }

    /** Builds a closed object: every listed field required, no other fields allowed. */
    static Map<String, Object> object(Object... namesAndSchemas) {
        var properties = new LinkedHashMap<String, Object>();
        for (int i = 0; i < namesAndSchemas.length; i += 2) {
            properties.put((String) namesAndSchemas[i], namesAndSchemas[i + 1]);
        }
        var object = new LinkedHashMap<String, Object>();
        object.put("type", "object");
        object.put("properties", properties);
        object.put("required", List.copyOf(properties.keySet()));
        object.put("additionalProperties", false);
        return object;
    }

    static Map<String, Object> text(String description) {
        return Map.of("type", "string", "description", description);
    }

    static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }

    static Map<String, Object> choices(Enum<?>[] values) {
        return Map.of("type", "string", "enum", Arrays.stream(values).map(Enum::name).toList());
    }
}
