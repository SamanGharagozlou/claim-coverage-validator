package io.github.samangharagozlou.claimcoverage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;
import static io.github.samangharagozlou.claimcoverage.ReviewEvidence.Supported;

/** A second reading can refer a material question. It never writes facts back into the rules. */
final class ClaimReview {
    private final ClaimReviewer provider;
    private final Set<String> approved;
    private final Profile profile;

    ClaimReview(ClaimReviewer provider, Set<String> approved) {
        this(provider, approved, Profile.STANDARD);
    }

    ClaimReview(ClaimReviewer provider, Set<String> approved, Profile profile) {
        this.profile = profile;
        this.provider = provider;
        this.approved = Set.copyOf(approved);
    }

    static ClaimReview configure(Function<String, String> env, String address) {
        String mode = env.apply("CLAIM_REVIEW_MODE");
        if (mode == null || mode.equals("off")) return new ClaimReview(null, Set.of());
        Profile profile = switch (mode) {
            case "anthropic" -> Profile.STANDARD;
            case "anthropic-narrative" -> Profile.NARRATIVE;
            default -> throw new IllegalArgumentException("Invalid review mode");
        };
        if (!"127.0.0.1".equals(address)) {
            throw new IllegalArgumentException("Invalid review mode or non-loopback server address");
        }
        String digests = env.apply(profile == Profile.NARRATIVE
                ? "CLAIM_NARRATIVE_ALLOWLIST" : "CLAIM_REVIEW_ALLOWLIST");
        if (digests == null || !digests.matches("[a-f0-9]{64}(,[a-f0-9]{64}){0,99}")) {
            throw new IllegalArgumentException("Expected approved synthetic claim digests");
        }
        String model = env.apply("CLAIM_REVIEW_MODEL");
        var adapter = new AnthropicReviewer(model == null ? "claude-sonnet-5-5" : model,
                env.apply("ANTHROPIC_API_KEY"), profile);
        return new ClaimReview(adapter, Set.copyOf(Arrays.asList(digests.split(","))), profile);
    }

    static String digest(String text) {
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 16_384) throw ReviewFailure.oversized();
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw ReviewFailure.blocked();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    Assessment apply(Document original, Policy policy, Claim claim, Assessment base) {
        if (provider == null || original.source() != Source.CLAIM || claim.reference() == null
                || !claim.reference().equals(policy.reference()) || !policy.issues().isEmpty()
                || policy.grant() == null || policy.period() == null || policy.deductible() == null
                || claim.incidentDate() == null || claim.incidentDate().isBefore(policy.period().start())
                || claim.incidentDate().isAfter(policy.period().end())) return base;

        if (profile == Profile.NARRATIVE) {
            return NarrativeReview.apply(provider, approved, original, policy, claim, base);
        }

        var commercial = Stream.of(Rule.COMMERCIAL, Rule.HIRE).filter(policy.clauses()::containsKey)
                .map(policy.clauses()::get).toList();
        if (base.decision() == NOT_COVERED && base.applicableExclusions().stream()
                .anyMatch(e -> e.status() == Status.APPLIED && !commercial.contains(e.clause()))) return base;
        boolean insurance = (base.decision() == COVERED || base.decision() == PARTIAL)
                && policy.waiver() != null && policy.waiver().requiresInsurance()
                && policy.deductible().amount().signum() > 0
                && DeductibleRules.independentFailure(policy.waiver(), claim) == null;
        if (commercial.isEmpty() && !insurance) return base;
        if (!approved.contains(digest(original.text()))) throw ReviewFailure.blocked();
        var sent = ReviewEvidence.select(original, claim, !commercial.isEmpty(), insurance);
        if (sent.passages().isEmpty()) return base;
        var findings = ReviewEvidence.validate(original, sent, provider.extract(sent.passages()));

        var work = workConcerns(claim, findings);
        if (!commercial.isEmpty() && !work.isEmpty()) {
            return refer(base, work, commercial);
        }
        if (insurance) {
            var cover = findings.stream().filter(s -> insuranceConcern(claim, s.finding())).toList();
            if (!cover.isEmpty()) return refer(base, cover, List.of());
        }
        return base;
    }

    private static List<Supported> workConcerns(Claim claim, List<Supported> findings) {
        var work = findings.stream().filter(s -> s.finding().actor() != Actor.THIRD_PARTY
                && s.finding().topic() == Topic.PAID_WORK
                && s.finding().time() != Time.BEFORE_INCIDENT && s.finding().time() != Time.AFTER_INCIDENT).toList();
        if (!claim.has(COMMERCIAL) && !claim.has(DELIVERY_PAYMENT_UNCLEAR)
                && work.stream().noneMatch(s -> s.finding().polarity() != Polarity.NEGATED)) return List.of();

        var concerns = new ArrayList<Supported>();
        for (var s : findings) {
            var f = s.finding();
            if (f.actor() == Actor.THIRD_PARTY || f.topic() != Topic.WRITTEN_ENDORSEMENT) continue;
            boolean disputed = f.time() == Time.AFTER_INCIDENT ? claim.has(ENDORSED) : switch (f.polarity()) {
                case AFFIRMED -> !claim.has(ENDORSED);
                case NEGATED -> !claim.has(NO_ENDORSEMENT);
                case UNKNOWN -> true;
            };
            if (disputed) concerns.add(s);
        }
        if (claim.has(ENDORSED) && concerns.isEmpty()) return List.of();
        for (var s : work) {
            if (workConcern(claim, s.finding())) concerns.add(s);
        }
        return concerns;
    }

    private static boolean workConcern(Claim claim, Finding f) {
        return switch (f.polarity()) {
            case AFFIRMED -> !claim.has(PAID_USE);
            case NEGATED -> claim.has(PAID_USE) && (!claim.has(NO_PAID_DELIVERY) || claim.has(PAID_DELIVERY));
            case UNKNOWN -> true;
        };
    }

    private static boolean insuranceConcern(Claim claim, Finding f) {
        if (f.topic() != Topic.THIRD_PARTY_INSURANCE || f.actor() != Actor.THIRD_PARTY) return false;
        if (f.time() == Time.AFTER_INCIDENT && f.polarity() == Polarity.NEGATED && claim.has(INSURED)) return false;
        if (f.time() != Time.AT_INCIDENT || f.polarity() == Polarity.UNKNOWN) return true;
        return f.polarity() == Polarity.AFFIRMED ? !claim.has(INSURED) : !claim.has(UNINSURED);
    }

    private static Assessment refer(Assessment base, List<Supported> concerns, List<String> clauses) {
        var evidence = new ArrayList<>(base.evidence());
        for (var concern : concerns) {
            Evidence source = concern.source();
            if (evidence.stream().noneMatch(e -> e.documentId().equals(source.documentId()) && e.line() == source.line())) {
                evidence.add(source);
            }
        }
        boolean coverage = !clauses.isEmpty();
        var exclusions = new ArrayList<>(base.applicableExclusions());
        for (String article : clauses) {
            exclusions.removeIf(e -> e.clause().equals(article));
            exclusions.add(new Exclusion(article, Status.UNRESOLVED));
        }
        String prior = base.requiresReview() ? base.notes() + " " : "";
        String lines = concerns.stream().map(s -> s.source().line()).distinct().sorted().toList().toString();
        String question = coverage
                ? "Was the insured driver doing paid work at impact, and was prior written endorsement in force?"
                : "Was the third party insured at impact, including under any replacement policy?";
        String notes = prior + "AI flagged a question about claim lines " + lines + ". " + question;
        return new Assessment(coverage ? UNCERTAIN : base.decision(), base.applicableCoverage(),
                List.copyOf(exclusions), null, List.copyOf(evidence), Confidence.LOW, notes, true);
    }
}
