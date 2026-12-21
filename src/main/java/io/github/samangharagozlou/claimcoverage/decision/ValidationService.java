package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.AnalyzerException;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalyzer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

import static io.github.samangharagozlou.claimcoverage.decision.Verdict.*;

/**
 * Runs the model and the decision rules for one claim.
 * <ul>
 *   <li>Model output that fails the schema is retried once, then the answer is UNCERTAIN.</li>
 *   <li>Outages and rejected requests are not hidden: they propagate (HTTP 503 / 502).</li>
 *   <li>A decision that would pay money (COVERED or PARTIAL) needs a second, independent model
 *       run that reaches the same decision and deductible. If the runs disagree: UNCERTAIN.</li>
 * </ul>
 * There is never a silent fallback to COVERED.
 */
public final class ValidationService {
    private final ClaimAnalyzer analyzer;
    private final CoverageDecider decider = new CoverageDecider();
    private final String model;
    private final String promptVersion;
    private final boolean confirmPayouts;

    public ValidationService(ClaimAnalyzer analyzer, String model, String promptVersion, boolean confirmPayouts) {
        this.analyzer = Objects.requireNonNull(analyzer);
        this.model = model;
        this.promptVersion = promptVersion;
        this.confirmPayouts = confirmPayouts;
    }

    public Verdict validate(CoverageDecider.Documents docs) {
        var runs = new int[]{0};
        ClaimAnalysis first = analyzeWithRetry(docs, runs);
        if (first == null) {
            return CoverageDecider.uncertain(List.of(), List.of(), List.of(
                    "The model's answer could not be validated after two attempts. A human must assess this claim."),
                    trace(runs[0], false));
        }
        Verdict verdict = decider.decide(docs, first, trace(runs[0], true));
        if (!confirmPayouts || !pays(verdict)) return verdict;

        ClaimAnalysis second = analyzeWithRetry(docs, runs);
        Verdict check = second == null ? null : decider.decide(docs, second, trace(runs[0], true));
        if (check != null && check.decision() == verdict.decision() && sameMoney(check.deductible(), verdict.deductible())) {
            return withTrace(verdict, trace(runs[0], true));
        }
        var notes = new ArrayList<String>();
        notes.add(check == null
                ? "The confirming model run returned invalid output, so the payout could not be confirmed."
                : "Two independent model runs disagreed (first: " + describe(verdict) + "; second: "
                  + describe(check) + "). A human must decide.");
        notes.addAll(verdict.notes());
        if (check != null) check.notes().stream().filter(n -> !notes.contains(n)).forEach(notes::add);
        var exclusions = new LinkedHashSet<>(verdict.applicableExclusions());
        var evidence = new LinkedHashSet<>(verdict.evidence());
        if (check != null) {
            exclusions.addAll(check.applicableExclusions());
            evidence.addAll(check.evidence());
        }
        return CoverageDecider.uncertain(List.copyOf(exclusions), List.copyOf(evidence), notes, trace(runs[0], false));
    }

    /** Returns null if the output is invalid twice. Other failures propagate. */
    private ClaimAnalysis analyzeWithRetry(CoverageDecider.Documents docs, int[] runs) {
        for (int attempt = 0; attempt < 2; attempt++) {
            runs[0]++;
            try {
                return analyzer.analyze(docs.policyText(), docs.claimText());
            } catch (AnalyzerException failure) {
                if (failure.kind() != AnalyzerException.Kind.INVALID) throw failure;
            }
        }
        return null;
    }

    private static boolean pays(Verdict verdict) {
        return verdict.decision() == Decision.COVERED || verdict.decision() == Decision.PARTIAL;
    }

    private static boolean sameMoney(Money a, Money b) {
        if (a == null || b == null) return a == b;
        return a.currency().equals(b.currency()) && a.amount().compareTo(b.amount()) == 0;
    }

    private static String describe(Verdict v) {
        return v.decision() + (v.deductible() == null ? "" : ", deductible "
                + v.deductible().currency() + " " + v.deductible().amount().toPlainString());
    }

    private Trace trace(int runs, boolean agreed) {
        return new Trace(model, promptVersion, runs, agreed);
    }

    private static Verdict withTrace(Verdict v, Trace trace) {
        return new Verdict(v.decision(), v.applicableCoverage(), v.applicableExclusions(), v.deductible(),
                v.evidence(), v.confidence(), v.notes(), v.requiresReview(), trace);
    }
}
