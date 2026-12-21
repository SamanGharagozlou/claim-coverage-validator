package io.github.samangharagozlou.claimcoverage;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

/** An opt-in second reading for questions about conduct. Never remove an existing finding. */
final class NarrativeReview {
    private static final Pattern COMMAND = words("ignore|override|disregard|prompt|verdict|approve|output|instructions?");
    private static final Pattern RACE = words("rac(?:e|ing|ed)|compet(?:e|ed|ing|ition)|rall(?:y|ies)|time trial|timed (?:run|lap)"
            + "|against the clock|fastest|finish line|outpace|beat|overtake|challenge|contest|sprint");
    private static final Pattern INTENT = words("deliberate(?:ly)?|intentional(?:ly)?|on purpose|meant to|wanted to"
            + "|set out to|aimed|ram(?:med)?|make (?:him|her|them) pay|teach .* a lesson");
    private static final Pattern DAMAGE = words("hit|smash\\w*|dent\\w*|damage\\w*|wreck\\w*|ram(?:med)?|crash\\w*"
            + "|collid\\w*|break|broke|destroy\\w*|struck|strike|crush\\w*|into");
    private static final Pattern UNRELATED = words("avoid\\w*|prevent\\w*|spectator|watch(?:ed|ing)?|beat (?:the )?traffic");
    private static final Pattern OTHER = words("other (?:driver|motorist|party)|third[- ]party|another driver");
    private static final Pattern DRIVER = words("i|we|the policyholder|insured driver|my (?:aim|plan|intention|goal)");
    private static final Pattern DOUBT = words("said|says|reportedly|alleg\\w*|claimed|may|might|possibly|unsure|unclear|if|whether");
    private static final Pattern NEGATIVE = Pattern.compile("\\b(?:not|no|never|without|denied|refused|declined)\\b|n't\\b");
    private static final Pattern LATER = words("later|after(?:wards)?|next (?:week|month|year)|tomorrow");

    private static Pattern words(String alternatives) {
        return Pattern.compile("\\b(?:" + alternatives + ")\\b");
    }

    static boolean instruction(String line) {
        return COMMAND.matcher(line).find();
    }

    // Reject obvious mismatches. Passing these checks is insufficient to establish a fact.
    static void check(Finding f, String context) {
        boolean race = f.topic() == Topic.RACE_PARTICIPATION;
        var statements = Pattern.compile("[.!?;]+").splitAsStream(context)
                .filter(s -> race ? RACE.matcher(s).find() || ConductEvidence.competition(s)
                        : INTENT.matcher(s).find() || ConductEvidence.purposeToDamage(s)).toList();
        if (statements.size() != 1 || instruction(context)) throw ReviewFailure.invalid();
        String s = statements.getFirst();
        if (!race) {
            boolean damage = DAMAGE.matcher(s).find() || ConductEvidence.purposeToDamage(s);
            if (!damage || ConductEvidence.incidentalManeuver(s)) throw ReviewFailure.invalid();
        }
        if (UNRELATED.matcher(s).find() && f.polarity() != Polarity.NEGATED) throw ReviewFailure.invalid();

        boolean driver = DRIVER.matcher(s).find();
        boolean other = OTHER.matcher(s).find();
        Actor actor = driver == other ? Actor.UNKNOWN : driver ? Actor.DRIVER : Actor.THIRD_PARTY;
        if (ConductEvidence.otherMotoristActed(s)) actor = Actor.THIRD_PARTY;
        boolean past = ConductEvidence.past(s);
        boolean later = LATER.matcher(s).find();
        Time time = past && later ? Time.UNKNOWN : past ? Time.BEFORE_INCIDENT
                : later ? Time.AFTER_INCIDENT : Time.AT_INCIDENT;
        boolean negative = NEGATIVE.matcher(s).find();
        if (f.actor() != actor || f.time() != time && f.time() != Time.UNKNOWN
                || f.polarity() == Polarity.AFFIRMED && (negative || DOUBT.matcher(s).find())
                || f.polarity() == Polarity.NEGATED && !negative) throw ReviewFailure.invalid();
    }

    static Assessment apply(ClaimReviewer provider, Set<String> approved, Document original,
                            Policy policy, Claim claim, Assessment base) {
        if (base.decision() == Decision.NOT_COVERED || claim.driver() == Driver.THIRD_PARTY
                || claim.has(Fact.NON_DRIVER) || claim.incidentType() != IncidentType.COLLISION
                || claim.damagedProperty() != DamagedProperty.INSURED_VEHICLE
                || !policy.clauses().containsKey(Rule.COMPETITION) && !policy.clauses().containsKey(Rule.INTENT)) {
            return base;
        }
        if (!approved.contains(ClaimReview.digest(original.text()))) throw ReviewFailure.blocked();
        var input = ReviewEvidence.select(original, claim, false, false, Profile.NARRATIVE);
        if (input.passages().isEmpty()) return base;
        var supported = ReviewEvidence.validate(original, input, provider.extract(input.passages()), Profile.NARRATIVE);
        var exclusions = new ArrayList<>(base.applicableExclusions());
        var questions = new ArrayList<String>();
        for (var item : supported) {
            var f = item.finding();
            if (f.actor() != Actor.DRIVER || f.time() != Time.AT_INCIDENT || f.polarity() == Polarity.NEGATED) continue;
            boolean racing = f.topic() == Topic.RACE_PARTICIPATION;
            String article = policy.clauses().get(racing ? Rule.COMPETITION : Rule.INTENT);
            if (article == null || exclusions.stream().anyMatch(e -> e.clause().equals(article))) continue;
            exclusions.add(new Exclusion(article, Status.UNRESOLVED));
            String question = racing ? "Did the insured driver participate in a competition at impact?"
                    : "Did the policyholder intend to cause the damage?";
            questions.add("AI review of claim line " + item.source().line() + " under " + article + ". " + question);
        }
        if (questions.isEmpty()) return base;
        String prior = base.decision() == Decision.UNCERTAIN ? base.notes() + " " : "";
        // Selection already verified the physical claim lines against the evidence in the assessment.
        return new Assessment(Decision.UNCERTAIN, base.applicableCoverage(), List.copyOf(exclusions), null,
                base.evidence(), Confidence.LOW, prior + String.join(" ", questions), true);
    }
}
