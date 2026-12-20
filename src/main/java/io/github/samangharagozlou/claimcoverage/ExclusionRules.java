package io.github.samangharagozlou.claimcoverage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Status.*;

final class ExclusionRules {
    record Evaluation(List<Exclusion> exclusions, String notes) {
        boolean applied() {
            return exclusions.stream().anyMatch(e -> e.status() == APPLIED);
        }
    }

    private final Map<String, Status> results = new LinkedHashMap<>();
    private final List<String> reasons = new ArrayList<>();
    private final Claim claim;

    private ExclusionRules(Claim claim) {
        this.claim = claim;
    }

    // Until prerequisites are established, retain relevant measurements without deciding the threshold.
    static List<Exclusion> impairmentCandidates(Policy policy, Claim claim) {
        var candidates = new LinkedHashSet<String>();
        var bac = policy.exclusion();
        if (bac != null && bac.supported() && hasBacIndicator(claim)) {
            candidates.add(bac.clause());
        }
        var terms = policy.clauses();
        if (terms.containsKey(Rule.DRUGS) && (claim.has(DRUGS) || claim.has(POSITIVE_DRUG_SCREEN))) {
            candidates.add(terms.get(Rule.DRUGS));
        }
        if (terms.containsKey(Rule.IMPAIRMENT) && (claim.has(IMPAIRED) || possibleImpairment(claim))) {
            candidates.add(terms.get(Rule.IMPAIRMENT));
        }
        return candidates.stream().map(clause -> new Exclusion(clause, UNRESOLVED)).toList();
    }

    private static boolean hasBacIndicator(Claim claim) {
        // A third-party reading alone leaves the driver's measurement open unless explicitly cleared.
        return claim.has(IMPAIRED) || claim.has(BAC_UNKNOWN)
                || claim.readings().stream().anyMatch(r -> r.subject() != Subject.THIRD_PARTY || !claim.has(NO_ALCOHOL));
    }

    private static boolean possibleImpairment(Claim claim) {
        return claim.has(BAC_UNKNOWN) || claim.readings().stream()
                .anyMatch(r -> r.subject() != Subject.THIRD_PARTY && r.value().signum() > 0);
    }

    static Evaluation evaluate(Policy policy, Claim claim) {
        var rules = new ExclusionRules(claim);
        if (policy.exclusion() != null) rules.alcohol(policy.exclusion());
        var terms = policy.clauses();
        rules.check(terms.get(Rule.INTENT), INTENTIONAL, ACCIDENTAL, "intentional damage by the policyholder");
        String drugs = terms.get(Rule.DRUGS);
        if (drugs != null && claim.has(DRUGS) && claim.has(NON_DRIVER)) {
            rules.record(drugs, UNRESOLVED, "verify whether the impaired person was driving");
        } else if (drugs != null && claim.has(POSITIVE_DRUG_SCREEN) && !claim.has(DRUGS)) {
            rules.record(drugs, UNRESOLVED, "verify driver impairment following a positive drug screen");
        } else {
            rules.check(drugs, DRUGS, NO_DRUGS, "driver impairment by controlled substances");
        }
        String impairment = terms.get(Rule.IMPAIRMENT);
        if (impairment != null && claim.has(IMPAIRED) && claim.has(NON_DRIVER)) {
            rules.record(impairment, UNRESOLVED, "verify whether the impaired person was driving");
        } else if (impairment != null && !claim.has(IMPAIRED) && possibleImpairment(claim)) {
            rules.record(impairment, UNRESOLVED, "verify impairment because the policy supplies no numeric limit");
        } else {
            rules.check(impairment, IMPAIRED, NO_ALCOHOL, "driver impairment by alcohol");
        }
        if (claim.has(DELIVERY_PERMISSION) && (terms.containsKey(Rule.COMMERCIAL) || terms.containsKey(Rule.HIRE))) {
            rules.reasons.add("The reported written delivery endorsement predates the incident.");
        }
        rules.commercial(terms.get(Rule.COMMERCIAL), COMMERCIAL);
        rules.commercial(terms.get(Rule.HIRE), PAID_USE);
        rules.event(terms);
        rules.unresolvedSignals(policy);
        var exclusions = rules.results.entrySet().stream().map(e -> new Exclusion(e.getKey(), e.getValue())).toList();
        return new Evaluation(exclusions, rules.reasons.isEmpty() ? "" : String.join(" ", rules.reasons) + " ");
    }

    private void unresolvedSignals(Policy policy) {
        var terms = policy.clauses();
        for (var signal : claim.signals()) {
            String article = switch (signal.rule()) {
                case COMMERCIAL -> terms.getOrDefault(Rule.COMMERCIAL, terms.get(Rule.HIRE));
                case COMPETITION -> terms.getOrDefault(Rule.COMPETITION, terms.get(Rule.CLOSED_COMPETITION));
                case DRUGS -> terms.getOrDefault(Rule.DRUGS, terms.get(Rule.IMPAIRMENT));
                case IMPAIRMENT -> policy.exclusion() == null ? terms.get(Rule.IMPAIRMENT) : policy.exclusion().clause();
                default -> terms.get(signal.rule());
            };
            if (article == null || results.get(article) == APPLIED) continue;
            if (signal.rule() == Rule.COMMERCIAL && claim.has(ENDORSED) && !claim.has(NO_ENDORSEMENT)) continue;
            record(article, UNRESOLVED, signal.reason());
        }
    }

    private void record(String article, Status status, String reason) {
        results.merge(article, status, (a, b) -> a == APPLIED ? a : b);
        reasons.add(article + (status == APPLIED ? " applies: " : " unresolved: ") + reason + ".");
    }

    private void check(String article, Fact positive, Fact negative, String description) {
        if (article == null || !claim.has(positive)) return;
        if (claim.has(negative)) record(article, UNRESOLVED, "conflicting evidence of " + description);
        else record(article, APPLIED, description);
    }

    private void commercial(String article, Fact requiredUse) {
        if (article == null) return;
        if (claim.has(COMMERCIAL_TIMING_UNCLEAR)) {
            record(article, UNRESOLVED, "verify commercial use and permission at the time of the incident");
            return;
        }
        if (!claim.has(requiredUse)) {
            if (!claim.has(ENDORSED) && (claim.has(DELIVERY_PAYMENT_UNCLEAR) || claim.has(COMMERCIAL))) {
                record(article, UNRESOLVED, "verify whether the vehicle was used for hire or reward");
            }
            return;
        }
        if (claim.has(PRIVATE) || (claim.has(PAID_DELIVERY) && claim.has(NO_PAID_DELIVERY))
                || (claim.has(ENDORSED) && claim.has(NO_ENDORSEMENT))) {
            record(article, UNRESOLVED, "conflicting evidence about commercial use or endorsement");
        } else if (claim.has(NO_ENDORSEMENT)) {
            record(article, APPLIED, "commercial use without the required written endorsement");
        } else if (!claim.has(ENDORSED)) {
            record(article, UNRESOLVED, "verify prior written endorsement for commercial use");
        } else {
            reasons.add("Prior written endorsement satisfies the commercial-use exception in " + article + ".");
        }
    }

    private void event(Map<Rule, String> clauses) {
        String competition = clauses.getOrDefault(Rule.COMPETITION, clauses.get(Rule.CLOSED_COMPETITION));
        String track = clauses.get(Rule.ALL_TRACK);
        String permit = clauses.get(Rule.PERMIT_RECREATIONAL);
        if (claim.has(TRACK) && track != null) {
            record(track, APPLIED, "all track sessions are excluded, regardless of timing");
        } else if (claim.has(CIRCUIT) && track != null) {
            record(track, UNRESOLVED, "a circuit location alone does not establish participation in a track session");
        } else if (competition != null && claim.has(COMPETITIVE)) {
            if (claim.has(NONCOMPETITIVE)) record(competition, UNRESOLVED, "conflicting event classification");
            else if (!clauses.containsKey(Rule.COMPETITION) && !claim.has(CLOSED_CIRCUIT)) {
                record(competition, UNRESOLVED, "verify whether the venue was a closed circuit");
            } else record(competition, APPLIED, "participation in competition");
        } else if (competition != null && claim.has(PARTICIPATION_UNCLEAR)) {
            record(competition, UNRESOLVED, "verify whether the insured driver participated in the event");
        } else if ((claim.has(TRACK) || claim.has(CIRCUIT)) && (competition != null || permit != null)) {
            if (permit != null && claim.has(NONCOMPETITIVE) && !claim.has(COMPETITIVE)) {
                reasons.add(permit + " expressly permits noncompetitive sessions.");
            } else {
                String against = claim.has(NONCOMPETITIVE) || claim.has(UNTIMED)
                        ? "the " + (claim.has(UNTIMED) ? "untimed " : "")
                            + (claim.has(NONCOMPETITIVE) ? "noncompetitive " : "")
                            + "session weighs against competition, but " : "";
                record(competition != null ? competition : permit, UNRESOLVED,
                        against + "verify event classification or the policy definition of competition");
            }
        }
    }

    private void alcohol(BacExclusion term) {
        List<Reading> readings = claim.readings().stream().filter(r -> r.subject() != Subject.THIRD_PARTY).toList();
        String article = term.clause();
        if (readings.isEmpty()) {
            if (hasBacIndicator(claim)) {
                record(article, UNRESOLVED, "missing policyholder BAC or unclear driver measurement");
            } else if (claim.has(NO_ALCOHOL)) {
                reasons.add("The report explicitly denies alcohol involvement.");
            }
            return;
        }
        boolean owner = claim.driver() == Driver.POLICYHOLDER;
        boolean ownerReading = readings.stream().anyMatch(r -> r.subject() == Subject.POLICYHOLDER);
        boolean driverReading = readings.stream().anyMatch(r -> r.subject() == Subject.DRIVER);
        boolean summary = readings.stream().anyMatch(r -> r.subject() == Subject.SUMMARY);
        boolean inferred = claim.driver() == Driver.UNKNOWN && claim.has(SINGLE_VEHICLE)
                && !claim.has(THIRD_PARTY) && claim.has(TESTED_HOLDER) && ownerReading && summary;
        if (claim.has(NON_DRIVER) || readings.stream().anyMatch(r -> r.subject() == Subject.UNSPECIFIED)
                || (term.policyholderOnly() || ownerReading) && !owner && !inferred
                || summary && ((!ownerReading && !driverReading) || claim.readings().size() != readings.size())) {
            record(article, UNRESOLVED, "verify whose BAC was measured and who was driving");
            return;
        }

        Reading first = readings.getFirst();
        if (readings.stream().map(Reading::unit).filter(u -> !u.isEmpty()).distinct().count() > 1
                || readings.stream().anyMatch(r -> !r.unit().isEmpty() && !term.unit().isEmpty()
                    && !r.unit().equals(term.unit()))
                || readings.stream().map(Reading::time).filter(t -> !t.isEmpty()).distinct().count() > 1) {
            record(article, UNRESOLVED, "verify measurement times and BAC units against the policy");
            return;
        }
        if (claim.has(BAC_UNKNOWN)) {
            record(article, UNRESOLVED, "confirm the BAC value, units and time of the incident measurement");
            return;
        }
        if (readings.stream().anyMatch(r -> first.value().compareTo(r.value()) != 0)
                || claim.has(NO_ALCOHOL) && first.value().signum() > 0) {
            record(article, UNRESOLVED, owner ? "conflicting policyholder BAC evidence" : "conflicting driver BAC evidence");
            return;
        }

        int comparison = first.value().compareTo(term.threshold());
        boolean excluded = term.operator().equals(">") ? comparison > 0 : comparison >= 0;
        if (excluded) results.put(article, APPLIED);
        String unit = term.unit().isEmpty() ? first.unit() : term.unit();
        if (inferred) {
            reasons.add("In this single-vehicle report, the tested policyholder is assumed to be the driver. "
                    + "The report does not explicitly identify the driver.");
        }
        reasons.add((owner || inferred ? "Policyholder" : "Driver") + " BAC " + first.value() + unit
                + (excluded ? " meets " : " does not meet ") + article
                + " (" + term.operator() + " " + term.threshold() + unit + ").");
        if (claim.has(FIRST_PERSON_DRIVER)) {
            reasons.add("The first-person driving account is assumed to be the policyholder's.");
        }
        if (readings.size() > 1) reasons.add("Equal readings corroborate one observation.");
        if (summary) reasons.add("The summary is attributed to the same driver as the narrative.");
        if (summary && unit.isEmpty()) reasons.add("A common BAC scale is assumed for the readings and threshold.");
    }
}
