package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;

final class CoverageRules {
    private static final Pattern REFERENCE = Pattern.compile("[\\w./-]+");

    enum IncidentType { COLLISION, OTHER, UNKNOWN }
    enum DamagedProperty { INSURED_VEHICLE, OTHER, UNKNOWN }
    enum Driver { POLICYHOLDER, THIRD_PARTY, UNKNOWN }

    record Period(LocalDate start, LocalDate end) {}
    record BacExclusion(String clause, String operator, BigDecimal threshold) {
        boolean supported() {
            return clause != null && !clause.isBlank() && threshold != null
                    && (">".equals(operator) || ">=".equals(operator));
        }
    }

    record Policy(String reference, Period period, Money deductible, String grant, BacExclusion exclusion,
                  List<Evidence> evidence, List<String> issues) {
        Policy {
            reference = usableReference(reference);
        }
    }

    record Claim(String reference, LocalDate incidentDate, IncidentType incidentType,
                 DamagedProperty damagedProperty, Driver driver, BigDecimal policyholderBac,
                 List<Evidence> evidence, List<String> issues) {
        Claim {
            reference = usableReference(reference);
        }
    }

    private static String usableReference(String value) {
        if (value == null || !REFERENCE.matcher(value).matches()
                || value.chars().noneMatch(Character::isLetterOrDigit)
                || value.equalsIgnoreCase("N/A") || value.equalsIgnoreCase("UNKNOWN")) {
            return null;
        }
        return value;
    }

    static boolean referencesConflict(Policy policy, Claim claim) {
        return policy.reference() != null && claim.reference() != null
                && !policy.reference().equals(claim.reference());
    }

    private static void checkPolicy(Policy policy, List<String> issues) {
        if (policy.reference() == null) {
            issues.add("the policy document (provide one valid policy number)");
        }
        Period period = policy.period();
        boolean completePeriod = period != null && period.start() != null && period.end() != null;
        if (completePeriod && period.start().isAfter(period.end())) {
            issues.add("reversed coverage period");
        }
        if (policy.grant() != null && policy.exclusion() != null && policy.grant().equals(policy.exclusion().clause())) {
            issues.add("duplicate article number");
        }
        // Preserve specific extraction errors instead of listing the same fields as missing.
        if (!policy.issues().isEmpty()) {
            issues.addAll(policy.issues());
            return;
        }
        if (!completePeriod) {
            issues.add("coverage period");
        }
        if (policy.grant() == null || policy.grant().isBlank()) {
            issues.add("collision grant");
        }
        if (policy.deductible() == null) {
            issues.add("deductible");
        }
        if (policy.exclusion() == null || !policy.exclusion().supported()) {
            issues.add("policyholder BAC exclusion");
        }
    }

    private static void checkClaim(Claim claim, List<String> issues) {
        if (claim.reference() == null) {
            issues.add("the claim document (provide one valid policy number)");
        }
        if (!claim.issues().isEmpty()) {
            issues.addAll(claim.issues());
            return;
        }
        if (claim.incidentDate() == null) {
            issues.add("incident date");
        }
        if (claim.incidentType() != IncidentType.COLLISION) {
            issues.add("whether the incident was a collision");
        }
        if (claim.damagedProperty() != DamagedProperty.INSURED_VEHICLE) {
            issues.add("whether the insured vehicle was damaged");
        }
        if (claim.driver() != Driver.POLICYHOLDER) {
            issues.add("whether the policyholder was driving");
        }
        if (claim.policyholderBac() == null) {
            issues.add("missing policyholder BAC");
        }
    }

    Assessment assess(Policy policy, Claim claim) {
        var evidence = Stream.concat(policy.evidence().stream(), claim.evidence().stream()).toList();
        var issues = new ArrayList<String>();
        checkPolicy(policy, issues);
        checkClaim(claim, issues);
        if (referencesConflict(policy, claim)) {
            issues.add("the policy numbers (select matching documents)");
        }
        BacExclusion exclusion = policy.exclusion();
        if (!issues.isEmpty()) {
            var candidates = exclusion == null ? List.<Exclusion>of()
                    : List.of(new Exclusion(exclusion.clause(), Status.UNRESOLVED));
            return new Assessment(UNCERTAIN, policy.grant(), candidates, null, evidence, Confidence.LOW,
                    "Review required. Verify " + String.join(", ", issues) + ".", true);
        }

        Period period = policy.period();
        if (claim.incidentDate().isBefore(period.start()) || claim.incidentDate().isAfter(period.end())) {
            return new Assessment(NOT_COVERED, policy.grant(), List.of(), null, evidence, Confidence.HIGH,
                    "Incident date falls outside the inclusive coverage period.", false);
        }

        int comparison = claim.policyholderBac().compareTo(exclusion.threshold());
        boolean excluded = switch (exclusion.operator()) {
            case ">" -> comparison > 0;
            case ">=" -> comparison >= 0;
            default -> throw new IllegalStateException("Unsupported parsed operator");
        };
        String condition = "Policyholder BAC " + claim.policyholderBac()
                + (excluded ? " meets " : " does not meet ") + exclusion.clause()
                + " (" + exclusion.operator() + " " + exclusion.threshold() + ").";
        if (excluded) {
            return new Assessment(NOT_COVERED, policy.grant(),
                    List.of(new Exclusion(exclusion.clause(), Status.APPLIED)), null, evidence,
                    Confidence.HIGH, condition + " Collision coverage is excluded.", false);
        }
        return new Assessment(COVERED, policy.grant(), List.of(), policy.deductible(), evidence,
                Confidence.HIGH, condition + " Collision coverage applies.", false);
    }
}
