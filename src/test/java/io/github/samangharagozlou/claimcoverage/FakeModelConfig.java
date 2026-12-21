package io.github.samangharagozlou.claimcoverage;

import io.github.samangharagozlou.claimcoverage.llm.FakeClaimAnalyzer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the real model with a fake in API tests. No test ever calls the Anthropic API. */
@TestConfiguration
class FakeModelConfig {
    @Bean
    @Primary
    FakeClaimAnalyzer fakeClaimAnalyzer() {
        return new FakeClaimAnalyzer();
    }
}
