package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static org.junit.jupiter.api.Assertions.*;

class CoverageRulesTest {
    private final CoverageRules rules = new CoverageRules();
    private final Period period = new Period(LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29));
    private final Money deductible = new Money(new BigDecimal("125.40"), "EUR");
    private final BacExclusion exclusion = new BacExclusion("Article 2", ">", new BigDecimal("0.55"));
    private final Policy policy = new Policy("A", period, deductible, "Article 1", exclusion, List.of(), List.of());

    @ParameterizedTest
    @CsvSource({"-, -", "N/A, 007", "007, UNKNOWN", "007, 7", ", A", "A, "})
    void cannotDecideWithoutEstablishedIdentity(String policyNumber, String claimNumber) {
        var policy = new Policy(policyNumber, period, deductible, "Article 1", exclusion, List.of(), List.of());
        var claim = new Claim(claimNumber, period.start(), IncidentType.COLLISION,
                DamagedProperty.INSURED_VEHICLE, Driver.POLICYHOLDER, BigDecimal.ONE, List.of(), List.of());
        assertReview(rules.assess(policy, claim));
    }

    @ParameterizedTest
    @CsvSource({
            "UNKNOWN,   INSURED_VEHICLE, POLICYHOLDER",
            "OTHER,     INSURED_VEHICLE, POLICYHOLDER",
            "COLLISION, UNKNOWN,         POLICYHOLDER",
            "COLLISION, OTHER,           POLICYHOLDER",
            "COLLISION, INSURED_VEHICLE, UNKNOWN",
            "COLLISION, INSURED_VEHICLE, THIRD_PARTY"
    })
    void requiresEachMaterialFactEvenWithoutParserIssues(IncidentType type, DamagedProperty damage, Driver driver) {
        for (BigDecimal bac : List.of(BigDecimal.ZERO, BigDecimal.ONE)) {
            var claim = new Claim("A", period.start(), type, damage, driver, bac, List.of(), List.of());
            assertReview(rules.assess(policy, claim));
        }
    }

    @ParameterizedTest
    @CsvSource({", 0.1", "2028-02-01, "})
    void requiresDateAndPolicyholderMeasurement(LocalDate date, BigDecimal bac) {
        var claim = new Claim("A", date, IncidentType.COLLISION, DamagedProperty.INSURED_VEHICLE,
                Driver.POLICYHOLDER, bac, List.of(), List.of());
        assertReview(rules.assess(policy, claim));
    }

    @Test
    void requiresCompletePolicyEvenWithoutParserIssues() {
        var claim = new Claim("A", period.start(), IncidentType.COLLISION, DamagedProperty.INSURED_VEHICLE,
                Driver.POLICYHOLDER, BigDecimal.ZERO, List.of(), List.of());
        var reversed = new Period(period.end(), period.start());
        for (var incomplete : List.of(
                new Policy("A", period, deductible, null, exclusion, List.of(), List.of()),
                new Policy("A", period, null, "Article 1", exclusion, List.of(), List.of()),
                new Policy("A", period, deductible, "Article 1", null, List.of(), List.of()),
                new Policy("A", null, deductible, "Article 1", exclusion, List.of(), List.of()),
                new Policy("A", reversed, deductible, "Article 1", exclusion, List.of(), List.of()))) {
            assertReview(rules.assess(incomplete, claim));
        }
    }

    private void assertReview(Assessment result) {
        assertEquals(Decision.UNCERTAIN, result.decision());
        assertTrue(result.requiresReview());
        assertEquals(Confidence.LOW, result.confidence());
        assertNull(result.deductible());
        assertTrue(result.applicableExclusions().stream().noneMatch(e -> e.status() == Status.APPLIED));
    }

    @ParameterizedTest
    @CsvSource({
            "2028-01-31, >,  0.1, NOT_COVERED",
            "2028-02-01, >,  0.1, COVERED",
            "2028-02-29, >,  0.1, COVERED",
            "2028-03-01, >,  0.1, NOT_COVERED",
            "2028-02-10, >,  0.550, COVERED",
            "2028-02-10, >=, 0.55, NOT_COVERED",
            "2028-02-10, >,  0.550000000000000001, NOT_COVERED"
    })
    void evaluatesPeriodAndExactThreshold(String date, String operator, BigDecimal bac, Decision expected) {
        var exclusion = new BacExclusion("Article 2", operator, new BigDecimal("0.55"));
        var policy = new Policy("A", period, deductible, "Article 1", exclusion, List.of(), List.of());
        var claim = new Claim("A", LocalDate.parse(date), IncidentType.COLLISION,
                DamagedProperty.INSURED_VEHICLE, Driver.POLICYHOLDER, bac, List.of(), List.of());

        Assessment result = rules.assess(policy, claim);
        assertEquals(expected, result.decision());
        assertEquals(expected == Decision.COVERED ? deductible : null, result.deductible());
        assertFalse(result.requiresReview());
        assertEquals(Confidence.HIGH, result.confidence());
    }
}
