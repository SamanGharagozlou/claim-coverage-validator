package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.util.List;

record Assessment(Decision decision, String applicableCoverage, List<Exclusion> applicableExclusions,
                  Money deductible, List<Evidence> evidence, Confidence confidence,
                  String notes, boolean requiresReview) {

    enum Decision { COVERED, NOT_COVERED, PARTIAL, UNCERTAIN }
    enum Confidence { HIGH, LOW }
    enum Status { APPLIED, UNRESOLVED }
    enum Source { POLICY, CLAIM }

    record Exclusion(String clause, Status status) {}
    record Money(BigDecimal amount, String currency) {}
    record Evidence(String documentId, Source sourceType, String field, String quote, int line) {}
}
