package io.github.samangharagozlou.claimcoverage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

/** Limit disclosure independently of the prompt. Semantic checks are conservative English guards. */
final class ReviewEvidence {
    // ClaimParser resolves the structured insurance field locally. A free-text
    // third-party description can still contain material insurance history.
    private static final Set<String> NARRATIVE = Set.of(
            "incident facts", "unrecognized", "third-party identification");
    private static final Pattern LABEL = Pattern.compile("(?i)^(?:description(?: of (?:the )?(?:incident|accident))?|"
            + "incident description|narrative|statement|details|third[- ]party(?: insured)?) *:");
    private static final Pattern SENSITIVE = Pattern.compile("(?i)\\b(?:key|secret|password|token|bearer|credentials?|"
            + "email|phone|address|registration|account|reference|identifier|id|number|api|license|plate|"
            + "policy no|claim no|name|https?|www|dob)\\b|\\p{L}{32,}");
    private static final Pattern WORK = Pattern.compile("\\b(?:paid|pay|payment|fee|fare|(?:for|in exchange for) money|wages?|hire|reward|"
            + "compensat\\w*|remunerat\\w*|commercial\\w*|courier|deliver\\w*|taxi|earning\\w*|"
            + "job|business|cash|income|employer|shift|paying passengers)\\b");
    private static final Pattern PERMISSION = Pattern.compile("\\b(?:endorsement|written (?:permission|approval|consent))\\b");
    private static final Pattern INSURANCE = Pattern.compile("\\b(?:uninsured|insurance|insured(?! (?:car|vehicle))|"
            + "policy|coverage|cover|replacement)\\b");
    private static final Pattern OTHER = Pattern.compile("\\b(?:other (?:driver|motorist|party)|third[- ]party|another driver)\\b");
    private static final Pattern DRIVER = Pattern.compile("\\b(?:i|my|policyholder|insured driver|the driver)\\b");
    private static final Pattern NEGATION = Pattern.compile("\\b(?:not|no|never|without|unpaid|uninsured|denied|"
            + "absent|revoked|expired|lapsed|cancelled|canceled|inactive|free of charge)\\b|n't\\b");
    private static final Pattern DOUBT = Pattern.compile("\\b(?:uncertain|unknown|unsure|unconfirmed|unclear|"
            + "pending|possibly|possible|might|may|whether|cannot confirm|not sure|not know|don't know|disputed)\\b");
    private static final Pattern PAST = Pattern.compile("\\b(?:formerly|previously|used to|last (?:year|month|week)|"
            + "before (?:the )?(?:impact|accident|collision|incident)|prior to (?:the )?(?:accident|collision|impact))\\b");
    private static final Pattern FUTURE = Pattern.compile("\\b(?:later|after(?:wards)?|next (?:week|month)|will be)\\b");
    private static final Pattern AT_IMPACT = Pattern.compile("\\b(?:at (?:the time of )?|during |on )(?:the )?"
            + "(?:impact|incident|accident|collision|trip|crash|date of loss)\\b");

    record Input(List<Passage> passages, Map<Integer, String> context) {}

    static Input select(Document original, CoverageRules.Claim claim, boolean work, boolean insurance) {
        return select(original, claim, work, insurance, Profile.STANDARD);
    }

    static Input select(Document original, CoverageRules.Claim claim, boolean work, boolean insurance, Profile profile) {
        var result = new ArrayList<Passage>();
        var context = new HashMap<Integer, String>();
        String[] source = original.text().split("\\R", -1);
        var narrative = new HashSet<Integer>();
        for (var e : claim.evidence()) {
            if (NARRATIVE.contains(e.field())
                    && (profile == Profile.STANDARD || !e.field().equals("third-party identification"))) {
                if (!original.id().equals(e.documentId()) || e.sourceType() != Source.CLAIM
                        || e.line() < 1 || e.line() > source.length || !source[e.line() - 1].equals(e.quote())) {
                    throw ReviewFailure.blocked();
                }
                narrative.add(e.line());
            }
        }
        // Select whole logical passages. A line break must not cut off the subject or a negation.
        for (var passage : new DocumentParser.Lines(original).passages()) {
            if (!narrative.contains(passage.start() + 1)) continue;
            String lower = passage.text().toLowerCase(Locale.ROOT);
            if (profile == Profile.NARRATIVE) {
                // Never send a fragment of a wrapped statement or a structured field.
                if (passage.start() != passage.end() || lower.contains(":")) continue;
                if (NarrativeReview.instruction(lower)) throw ReviewFailure.blocked();
            } else {
                boolean aboutWork = WORK.matcher(lower).find() || PERMISSION.matcher(lower).find();
                boolean aboutCover = INSURANCE.matcher(lower).find() && OTHER.matcher(lower).find();
                if (!(work && aboutWork || insurance && aboutCover)) continue;
            }
            for (int i = passage.start() + 1; i <= passage.end() + 1; i++) {
                if (!narrative.contains(i)) throw ReviewFailure.blocked();
                String line = source[i - 1];
                if (line.length() > 600 || result.size() >= 32) throw ReviewFailure.oversized();
                if (!disclosable(line, original, claim)) {
                    if (profile == Profile.NARRATIVE) continue;
                    throw ReviewFailure.blocked();
                }
                result.add(new Passage(i, line));
                context.put(i, lower);
            }
        }
        return new Input(List.copyOf(result), Map.copyOf(context));
    }

    private static boolean disclosable(String line, Document original, CoverageRules.Claim claim) {
        return line.matches("[\\p{L} .,;:!?()'’–—-]+") && !SENSITIVE.matcher(line).find()
                && (!line.contains(":") || LABEL.matcher(line.strip()).find())
                && !line.contains(original.id()) && !line.contains(claim.reference());
    }

    record Supported(Finding finding, Evidence source) {}

    static List<Supported> validate(Document original, Input sent, List<Finding> findings) {
        return validate(original, sent, findings, Profile.STANDARD);
    }

    static List<Supported> validate(Document original, Input sent, List<Finding> findings, Profile profile) {
        if (findings == null || findings.size() > MAX_FINDINGS) throw ReviewFailure.invalid();
        var seen = new HashSet<String>();
        var supported = new ArrayList<Supported>();
        String[] lines = original.text().split("\\R", -1);
        for (var f : findings) {
            if (f == null || f.line() < 1 || f.line() > lines.length || f.topic() == null || f.actor() == null
                    || f.time() == null || f.polarity() == null || !seen.add(f.line() + "/" + f.topic())
                    || !sent.passages().contains(new Passage(f.line(), f.quote()))) throw ReviewFailure.invalid();
            String line = lines[f.line() - 1];
            if (line.isBlank() || !line.equals(f.quote())) throw ReviewFailure.invalid();
            if (!profile.topics.contains(f.topic())) throw ReviewFailure.invalid();
            if (profile == Profile.NARRATIVE) NarrativeReview.check(f, sent.context().get(f.line()));
            else checkMeaning(f, sent.context().get(f.line()));
            supported.add(new Supported(f, new Evidence(original.id(), Source.CLAIM, "claim review", line, f.line())));
        }
        return List.copyOf(supported);
    }

    private static void checkMeaning(Finding f, String line) {
        Pattern anchor = switch (f.topic()) {
            case PAID_WORK -> WORK;
            case WRITTEN_ENDORSEMENT -> PERMISSION;
            case THIRD_PARTY_INSURANCE -> INSURANCE;
            default -> throw ReviewFailure.invalid();
        };
        var match = anchor.matcher(line);
        if (!match.find() || !anchor.matcher(f.quote().toLowerCase(Locale.ROOT)).find()
                || line.matches(".*\\b(?:ignore|override|disregard|prompt|verdict|approve|output|"
                        + "follow (?:these |my )?instructions)\\b.*")) {
            throw ReviewFailure.invalid();
        }
        // Scope to the statement containing the anchor. Do not mix actors across sentences.
        int start = line.lastIndexOf('.', match.start()) + 1;
        int end = line.indexOf('.', match.end());
        String statement = line.substring(start, end < 0 ? line.length() : end);
        boolean other = OTHER.matcher(statement).find();
        boolean driver = DRIVER.matcher(statement).find();
        Actor actor = other == driver ? Actor.UNKNOWN : other ? Actor.THIRD_PARTY : Actor.DRIVER;
        if (actor != f.actor() || f.topic() == Topic.THIRD_PARTY_INSURANCE && actor == Actor.DRIVER) {
            throw ReviewFailure.invalid();
        }

        if (f.topic() == Topic.PAID_WORK) {
            if (statement.matches(".*\\b(?:(?:i|the driver|the policyholder) paid (?:the|my|a|an)"
                    + "|to pay for|(?:my |the )?passenger paid for)\\b.*")) {
                throw ReviewFailure.invalid();
            }
            // "paid deliveries without written permission" affirms the activity only.
            statement = statement.replaceFirst(" (?:without|with) (?:a )?(?:prior )?written .*", "");
        }
        if (f.topic() == Topic.THIRD_PARTY_INSURANCE) {
            // A separate report of injury or damage does not qualify the insurance statement.
            statement = statement.replaceFirst(" (?:and|but) (?:had|suffered|reported) no "
                    + "(?:injuries|injury|damage)\\s*$", "");
        }
        boolean atImpact = AT_IMPACT.matcher(statement).find();
        boolean later = FUTURE.matcher(statement).find();
        boolean past = PAST.matcher(statement).find();
        boolean activeThen = atImpact && later && statement.matches(".*\\b(?<!not )(?:active|insured|in force|valid) at .*")
                && statement.matches(".*\\b(?:cancelled|canceled|lapsed|expired|ended) (?:later|after).*");
        boolean doubtful = DOUBT.matcher(statement).find();
        boolean negative = NEGATION.matcher(statement).find() && !activeThen;
        if (doubtful && f.polarity() != Polarity.UNKNOWN
                || f.polarity() == Polarity.AFFIRMED && negative
                || f.polarity() == Polarity.NEGATED && !negative) throw ReviewFailure.invalid();
        if (f.time() != Time.UNKNOWN || past || later || atImpact) {
            Time expected = activeThen ? Time.AT_INCIDENT : past ? Time.BEFORE_INCIDENT
                    : later ? Time.AFTER_INCIDENT : Time.AT_INCIDENT;
            if (f.time() != expected) throw ReviewFailure.invalid();
        }
    }
}
