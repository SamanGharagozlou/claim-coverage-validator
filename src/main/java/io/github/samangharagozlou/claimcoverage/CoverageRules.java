package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;

final class CoverageRules {
    private static final Pattern REFERENCE = Pattern.compile("[\\w./-]+");

    enum IncidentType { COLLISION, OTHER, UNKNOWN }
    enum DamagedProperty { INSURED_VEHICLE, OTHER, UNKNOWN }
    enum Driver { POLICYHOLDER, THIRD_PARTY, UNKNOWN }
    enum Subject { POLICYHOLDER, DRIVER, THIRD_PARTY, SUMMARY, UNSPECIFIED }
    enum Rule { INTENT, COMPETITION, CLOSED_COMPETITION, ALL_TRACK, PERMIT_RECREATIONAL,
        DRUGS, IMPAIRMENT, COMMERCIAL, HIRE, BELONGINGS }
    enum Fact {
        THIRD_PARTY, NO_THIRD_PARTY, IDENTIFIED, UNIDENTIFIED, INSURED, UNINSURED, INACTIVE_POLICY_AT_INCIDENT, INSURANCE_PENDING,
        STATIONARY, MOVING, REAR_ENDED, ADMISSION, NO_FAULT, AT_FAULT,
        TRACK, CIRCUIT, CLOSED_CIRCUIT, COMPETITIVE, NONCOMPETITIVE, PARTICIPATION_UNCLEAR, UNTIMED, PAID_USE,
        PAID_DELIVERY, NO_PAID_DELIVERY, DELIVERY_PERMISSION, DELIVERY_PAYMENT_UNCLEAR, COMMERCIAL_TIMING_UNCLEAR,
        INTENTIONAL, ACCIDENTAL, COMMERCIAL, PRIVATE, ENDORSED, NO_ENDORSEMENT,
        IMPAIRED, NO_ALCOHOL, DRUGS, NO_DRUGS, BAC_UNKNOWN, FIRST_PERSON_DRIVER, BELONGINGS,
        TESTED_HOLDER, NON_DRIVER, POSITIVE_DRUG_SCREEN, SINGLE_VEHICLE
    }

    record Period(LocalDate start, LocalDate end) {}
    record Waiver(String clause, boolean requiresIdentification, boolean requiresInsurance) {}
    record Reading(Subject subject, BigDecimal value, String unit, String time) {}
    record BacExclusion(String clause, String operator, BigDecimal threshold, String unit, boolean policyholderOnly) {
        BacExclusion(String clause, String operator, BigDecimal threshold) {
            this(clause, operator, threshold, "", true);
        }

        boolean supported() {
            return clause != null && !clause.isBlank() && threshold != null
                    && (">".equals(operator) || ">=".equals(operator));
        }
    }

    record Policy(String reference, Period period, Money deductible, String grant, BacExclusion exclusion,
                  Map<Rule, String> clauses, Waiver waiver, List<Evidence> evidence, List<String> issues) {
        Policy {
            reference = usableReference(reference);
            clauses = Map.copyOf(clauses);
            evidence = List.copyOf(evidence);
            issues = List.copyOf(issues);
        }

        // A caller supplying a single BAC clause expects a complete threshold rule.
        Policy(String reference, Period period, Money deductible, String grant, BacExclusion exclusion,
               List<Evidence> evidence, List<String> issues) {
            this(reference, period, deductible, grant, exclusion, Map.of(), null, evidence,
                    exclusion == null ? Stream.concat(issues.stream(), Stream.of("missing policyholder BAC exclusion")).toList()
                            : issues);
        }
    }

    record Claim(String reference, LocalDate incidentDate, IncidentType incidentType,
                 DamagedProperty damagedProperty, Driver driver, List<Reading> readings,
                 Set<Fact> facts, List<Evidence> evidence, List<String> issues, List<ExclusionSignal> signals) {
        Claim {
            signals = List.copyOf(signals);
            reference = usableReference(reference);
            readings = List.copyOf(readings);
            facts = Set.copyOf(facts);
            evidence = List.copyOf(evidence);
            issues = List.copyOf(issues);
        }

        Claim(String reference, LocalDate date, IncidentType type, DamagedProperty damage, Driver driver,
              List<Reading> readings, Set<Fact> facts, List<Evidence> evidence, List<String> issues) {
            this(reference, date, type, damage, driver, readings, facts, evidence, issues, List.of());
        }

        Claim(String reference, LocalDate date, IncidentType type, DamagedProperty damage, Driver driver,
              BigDecimal bac, List<Evidence> evidence, List<String> issues) {
            this(reference, date, type, damage, driver,
                    bac == null ? List.of() : List.of(new Reading(Subject.POLICYHOLDER, bac, "", "")),
                    bac == null ? Set.of(Fact.BAC_UNKNOWN) : Set.of(), evidence, issues);
        }

        boolean has(Fact fact) {
            return facts.contains(fact);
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

    private static void documentIssues(List<String> issues, String document, String reference, List<String> parsed) {
        if (reference != null) {
            issues.addAll(parsed);
            return;
        }
        String reason = "invalid reference";
        for (String issue : parsed) {
            switch (issue) {
                case "missing policy number" -> reason = "missing reference";
                case "duplicate or conflicting policy number" -> reason = issue;
                default -> issues.add(issue);
            }
        }
        issues.add("the " + document + " document (" + reason + ", provide one valid policy number)");
    }

    // Keep a parser diagnosis when available, with a fallback for directly constructed inputs.
    private static void missingField(List<String> issues, String field) {
        if (!issues.contains("missing " + field) && !issues.contains("invalid " + field)
                && !issues.contains("duplicate or conflicting " + field)) issues.add("missing " + field);
    }

    private static List<String> prerequisites(Policy policy, Claim claim) {
        var issues = new ArrayList<String>();
        documentIssues(issues, "policy", policy.reference(), policy.issues());
        documentIssues(issues, "claim", claim.reference(), claim.issues());
        if (referencesConflict(policy, claim)) issues.add("the policy numbers (select matching documents)");

        Period period = policy.period();
        if (period == null || period.start() == null || period.end() == null) {
            missingField(issues, "coverage period");
        } else if (period.start().isAfter(period.end())) {
            issues.add("reversed coverage period");
        }
        if (policy.grant() == null || policy.grant().isBlank()) issues.add("collision grant");
        if (policy.deductible() == null) missingField(issues, "deductible");
        if (policy.exclusion() != null && !policy.exclusion().supported()) issues.add("BAC exclusion");
        if (claim.incidentDate() == null) missingField(issues, "incident date");
        if (claim.incidentType() != IncidentType.COLLISION) issues.add("whether the incident was a collision");
        if (claim.damagedProperty() != DamagedProperty.INSURED_VEHICLE) issues.add("damage to the insured vehicle");
        return issues.stream().distinct().toList();
    }

    Assessment assess(Policy policy, Claim claim) {
        var evidence = Stream.concat(policy.evidence().stream(), claim.evidence().stream()).toList();
        List<String> issues = prerequisites(policy, claim);
        if (!issues.isEmpty()) {
            var candidates = new ArrayList<>(ExclusionRules.impairmentCandidates(policy, claim));
            String notes = "Review required. Verify " + String.join(", ", issues) + ".";
            // Preserve relevant questions without applying exclusions to an incomplete claim.
            if (issues.stream().allMatch(issue -> issue.startsWith("unsupported CLAIM line "))) {
                var provisional = ExclusionRules.evaluate(policy, claim);
                for (Exclusion e : provisional.exclusions()) {
                    var candidate = new Exclusion(e.clause(), Status.UNRESOLVED);
                    if (!candidates.contains(candidate)) candidates.add(candidate);
                }
                if (provisional.applied()) notes += " Verify the indicated exclusions against the incomplete account.";
                else if (!provisional.exclusions().isEmpty()) notes += " " + provisional.notes().strip();
            }
            return new Assessment(UNCERTAIN, policy.grant(), candidates, null, evidence, Confidence.LOW, notes, true);
        }

        Period period = policy.period();
        if (claim.incidentDate().isBefore(period.start()) || claim.incidentDate().isAfter(period.end())) {
            return new Assessment(NOT_COVERED, policy.grant(), List.of(), null, evidence, Confidence.HIGH,
                    "Incident date falls outside the inclusive coverage period.", false);
        }

        var evaluation = ExclusionRules.evaluate(policy, claim);
        if (evaluation.applied()) {
            return new Assessment(NOT_COVERED, policy.grant(), evaluation.exclusions(), null, evidence,
                    Confidence.HIGH, evaluation.notes() + "Collision coverage is excluded.", false);
        }
        // A firm claim-wide denial above overrides both items. A question about the vehicle
        // does not erase an independently excluded item, whether raised locally or by review.
        boolean mixed = claim.has(Fact.BELONGINGS);
        String belongings = policy.clauses().get(Rule.BELONGINGS);
        if (!evaluation.exclusions().isEmpty()) {
            var pending = new ArrayList<>(evaluation.exclusions());
            String notes = evaluation.notes();
            if (mixed && belongings != null) {
                pending.addFirst(new Exclusion(belongings, Status.APPLIED));
                notes += belongings + " excludes personal belongings. Vehicle coverage remains unresolved. ";
            }
            return new Assessment(UNCERTAIN, policy.grant(), List.copyOf(pending), null, evidence,
                    Confidence.LOW, notes + "Review required.", true);
        }

        if (mixed && belongings == null) {
            return new Assessment(UNCERTAIN, policy.grant(), List.of(), null, evidence, Confidence.LOW,
                    evaluation.notes() + "Verify coverage of the separately claimed personal belongings.", true);
        }
        var exclusions = mixed ? List.of(new Exclusion(belongings, Status.APPLIED)) : List.<Exclusion>of();
        String coverage = mixed
                ? policy.grant() + " covers vehicle collision damage. " + belongings
                    + " excludes personal belongings. The deductible applies only to the vehicle."
                : "Collision coverage applies.";
        var amount = DeductibleRules.evaluate(policy, claim);
        boolean review = amount.money() == null;
        return new Assessment(mixed ? PARTIAL : COVERED, policy.grant(), exclusions, amount.money(), evidence,
                review ? Confidence.LOW : Confidence.HIGH, evaluation.notes() + coverage + amount.note(), review);
    }
}
