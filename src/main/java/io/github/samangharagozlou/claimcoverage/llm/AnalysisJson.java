package io.github.samangharagozlou.claimcoverage.llm;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

import static io.github.samangharagozlou.claimcoverage.llm.AnalyzerException.Kind.INVALID;

/**
 * Strict parser for the model's answer. Unknown, missing, duplicate or null fields, unknown
 * enum values, wrong types and trailing text all fail. The real adapter and the test fake
 * both use this class, so tests exercise the same rules as production.
 */
public final class AnalysisJson {
    static final JsonMapper JSON = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .withCoercionConfig(LogicalType.Textual, config -> {
                config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
                config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
                config.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
            })
            .build();

    private AnalysisJson() {}

    public static ClaimAnalysis parse(String json) {
        try {
            return JSON.readValue(json, ClaimAnalysis.class);
        } catch (RuntimeException malformed) {
            throw invalid();
        }
    }

    public static Challenge parseChallenge(String json) {
        try {
            return JSON.readValue(json, Challenge.class);
        } catch (RuntimeException malformed) {
            throw invalid();
        }
    }

    static AnalyzerException invalid() {
        return new AnalyzerException(INVALID, "Model output did not match the expected schema.");
    }
}
