package io.github.samangharagozlou.claimcoverage;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import io.github.samangharagozlou.claimcoverage.decision.ValidationService;
import io.github.samangharagozlou.claimcoverage.llm.AnthropicClaimAnalyzer;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalyzer;
import io.github.samangharagozlou.claimcoverage.llm.ClaimChallenger;
import io.github.samangharagozlou.claimcoverage.llm.ClaimModel;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

@SpringBootApplication
public class ClaimCoverageApplication {
    public static void main(String[] args) {
        SpringApplication.run(ClaimCoverageApplication.class, args);
    }

    /** The real model (analysis and payout check). Tests replace this bean with a fake. */
    @Bean
    ClaimModel claimModel() {
        return AnthropicClaimAnalyzer.fromEnvironment(System::getenv);
    }

    /**
     * CLAIM_CHECK_PAYOUTS=false turns off the adversarial check before COVERED and PARTIAL
     * decisions (cheaper, less safe). It is on by default.
     */
    @Bean
    ValidationService validationService(ClaimAnalyzer analyzer, ClaimChallenger challenger) {
        String model = System.getenv("CLAIM_MODEL");
        boolean confirm = !"false".equalsIgnoreCase(String.valueOf(System.getenv("CLAIM_CHECK_PAYOUTS")).strip());
        return new ValidationService(analyzer, challenger, model == null || model.isBlank() ? AnthropicClaimAnalyzer.DEFAULT_MODEL
                : model.strip(), AnthropicClaimAnalyzer.PROMPT_VERSION, confirm);
    }

    @Bean
    JsonMapperBuilderCustomizer jsonContract() {
        return builder -> builder.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .withCoercionConfig(LogicalType.Textual, config -> {
                    config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
                    config.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
                    config.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
                });
    }
}
