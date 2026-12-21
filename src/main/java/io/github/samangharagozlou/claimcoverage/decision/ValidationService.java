package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.AnalyzerException;
import io.github.samangharagozlou.claimcoverage.llm.Challenge;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalyzer;
import io.github.samangharagozlou.claimcoverage.llm.ClaimChallenger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import static io.github.samangharagozlou.claimcoverage.decision.Verdict.*;

/**
 * Runs the model and the decision rules for one claim.
 * <ul>
 *   <li>Model output that fails the schema is retried once, then the answer is UNCERTAIN.</li>
 *   <li>Outages and rejected requests are not hidden: they propagate (HTTP 503 / 502).</li>
 *   <li>A decision that would pay money (COVERED or PARTIAL) is challenged first: a second call
 *       with an adversarial prompt looks for the strongest reason an exclusion applies. A STRONG
 *       argument with a verified claim quote turns the decision into UNCERTAIN.</li>
 * </ul>
 * Why a different prompt and not the same one twice: the evaluation showed that a repeated
 * run of the same prompt repeats the same mistake (correlated errors).
 * There is never a silent fallback to COVERED.
 */
public final class ValidationService {
    private final ClaimAnalyzer analyzer;
    private final ClaimChallenger challenger;
    private final CoverageDecider decider = new CoverageDecider();
    private final String model;
    private final String promptVersion;
    private final boolean checkPayouts;

    public ValidationService(ClaimAnalyzer analyzer, ClaimChallenger challenger, String model,
                             String promptVersion, boolean checkPayouts) {
        this.analyzer = Objects.requireNonNull(analyzer);
        this.challenger = Objects.requireNonNull(challenger);
        this.model = model;
        this.promptVersion = promptVersion;
        this.checkPayouts = checkPayouts;
    }

    public Verdict validate(CoverageDecider.Documents docs) {
        var runs = new int[]{0};
        ClaimAnalysis analysis = withRetry(() -> analyzer.analyze(docs.policyText(), docs.claimText()), runs);
        if (analysis == null) {
            return CoverageDecider.uncertain(List.of(), List.of(), List.of(
                    "The model's answer could not be validated after two attempts. A human must assess this claim."),
                    trace(runs[0], PayoutCheck.NOT_RUN));
        }
        Verdict verdict = decider.decide(docs, analysis, trace(runs[0], PayoutCheck.NOT_RUN));
        if (!checkPayouts || !pays(verdict)) return verdict;

        Challenge challenge = withRetry(() -> challenger.challenge(docs.policyText(), docs.claimText()), runs);
        if (challenge != null && !coversEveryExclusion(challenge, analysis)) challenge = null;
        if (challenge == null) {
            var notes = new ArrayList<String>(List.of("The check before payout returned invalid or incomplete output, "
                    + "so the payout could not be confirmed. A human must decide."));
            notes.addAll(verdict.notes());
            return CoverageDecider.uncertain(verdict.applicableExclusions(), verdict.evidence(), notes,
                    trace(runs[0], PayoutCheck.INVALID));
        }

        var policy = new QuoteVerifier(docs.policyText());
        var claim = new QuoteVerifier(docs.claimText());
        var doubts = challenge.challenges().stream()
                .filter(c -> c.strength() == Challenge.Strength.STRONG)
                .filter(c -> claim.contains(c.claimQuote()) && policy.contains(c.policyQuote()))
                .toList();
        if (doubts.isEmpty()) return withTrace(verdict, trace(runs[0], PayoutCheck.PASSED));

        var exclusions = new ArrayList<Clause>();
        var evidence = new LinkedHashSet<Evidence>();
        var notes = new ArrayList<String>();
        for (var d : doubts) {
            String article = CoverageDecider.articleId(d.article());
            exclusions.add(new Clause(article, "UNCLEAR", d.argument()));
            evidence.add(new Evidence(Source.POLICY, docs.policyId(), article, d.policyQuote()));
            evidence.add(new Evidence(Source.CLAIM, docs.claimId(), article, d.claimQuote()));
            notes.add("Before payout, a second review found a reasonable reading under which Article "
                    + article + " applies: " + d.argument());
        }
        notes.add("The first review found the claim " + verdict.decision() + ". A human must decide which reading is right.");
        evidence.addAll(verdict.evidence());
        return CoverageDecider.uncertain(exclusions, List.copyOf(evidence), notes, trace(runs[0], PayoutCheck.RAISED_DOUBT));
    }

    /** The challenger must address every exclusion the analysis found; a skipped one is not a pass. */
    private static boolean coversEveryExclusion(Challenge challenge, ClaimAnalysis analysis) {
        Set<String> needed = new TreeSet<>();
        analysis.exclusions().forEach(e -> needed.add(CoverageDecider.articleId(e.article())));
        challenge.challenges().forEach(c -> needed.remove(CoverageDecider.articleId(c.article())));
        return needed.isEmpty();
    }

    /** Returns null if the output is invalid twice. Other failures propagate. */
    private static <T> T withRetry(Supplier<T> call, int[] runs) {
        for (int attempt = 0; attempt < 2; attempt++) {
            runs[0]++;
            try {
                return call.get();
            } catch (AnalyzerException failure) {
                if (failure.kind() != AnalyzerException.Kind.INVALID) throw failure;
            }
        }
        return null;
    }

    private static boolean pays(Verdict verdict) {
        return verdict.decision() == Decision.COVERED || verdict.decision() == Decision.PARTIAL;
    }

    private Trace trace(int runs, PayoutCheck check) {
        return new Trace(model, promptVersion, runs, check);
    }

    private static Verdict withTrace(Verdict v, Trace trace) {
        return new Verdict(v.decision(), v.applicableCoverage(), v.applicableExclusions(), v.deductible(),
                v.evidence(), v.confidence(), v.notes(), v.requiresReview(), trace);
    }
}
