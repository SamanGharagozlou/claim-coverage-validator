package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.AnalyzerException;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalyzer;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static io.github.samangharagozlou.claimcoverage.decision.Verdict.Decision.*;
import static io.github.samangharagozlou.claimcoverage.llm.AnalyzerException.Kind.*;
import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Status.APPLIES;
import static org.junit.jupiter.api.Assertions.*;

class ValidationServiceTest {
    private static final ClaimAnalysis COVERED_ANSWER = new Analyses().build();
    private static final ClaimAnalysis EXCLUDED_ANSWER =
            new Analyses().exclusion("4.1", APPLIES, "The insured car was parked").build();

    /** Replies in order; counts calls. */
    private static final class Scripted implements ClaimAnalyzer {
        final Deque<Supplier<ClaimAnalysis>> replies = new ArrayDeque<>();
        int calls;

        Scripted then(ClaimAnalysis answer) {
            replies.add(() -> answer);
            return this;
        }

        Scripted fail(AnalyzerException.Kind kind) {
            replies.add(() -> {
                throw new AnalyzerException(kind, "scripted " + kind);
            });
            return this;
        }

        @Override
        public ClaimAnalysis analyze(String policy, String claim) {
            calls++;
            var next = replies.poll();
            if (next == null) throw new AssertionError("unexpected extra model call");
            return next.get();
        }
    }

    private static Verdict run(Scripted model) {
        return new ValidationService(model, "test-model", "assess-v1", true).validate(Analyses.DOCS);
    }

    @Test
    void payoutIsConfirmedByASecondRun() {
        var model = new Scripted().then(COVERED_ANSWER).then(COVERED_ANSWER);
        var v = run(model);
        assertEquals(COVERED, v.decision());
        assertEquals(2, model.calls);
        assertEquals(2, v.trace().modelRuns());
        assertTrue(v.trace().runsAgreed());
    }

    @Test
    void disagreeingRunsGiveUncertain() {
        var model = new Scripted().then(COVERED_ANSWER).then(EXCLUDED_ANSWER);
        var v = run(model);
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(v.notes().get(0).contains("disagreed"));
        assertFalse(v.trace().runsAgreed());
        assertTrue(v.requiresReview());
        assertFalse(v.applicableExclusions().isEmpty(), "the exclusion from the second run is shown");
    }

    @Test
    void denialNeedsNoSecondRun() {
        var model = new Scripted().then(EXCLUDED_ANSWER);
        assertEquals(NOT_COVERED, run(model).decision());
        assertEquals(1, model.calls);
    }

    @Test
    void secondRunCanBeSwitchedOff() {
        var model = new Scripted().then(COVERED_ANSWER);
        var v = new ValidationService(model, "m", "p", false).validate(Analyses.DOCS);
        assertEquals(COVERED, v.decision());
        assertEquals(1, model.calls);
    }

    @Test
    void invalidOutputIsRetriedOnce() {
        var model = new Scripted().fail(INVALID).then(EXCLUDED_ANSWER);
        assertEquals(NOT_COVERED, run(model).decision());
        assertEquals(2, model.calls);
    }

    @Test
    void invalidTwiceGivesUncertainNeverCovered() {
        var model = new Scripted().fail(INVALID).fail(INVALID);
        var v = run(model);
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(v.notes().get(0).contains("could not be validated"));
        assertEquals(2, model.calls);
    }

    @Test
    void invalidConfirmingRunGivesUncertain() {
        var model = new Scripted().then(COVERED_ANSWER).fail(INVALID).fail(INVALID);
        assertEquals(UNCERTAIN, run(model).decision());
    }

    @Test
    void outageIsNotHiddenAndNotRetried() {
        for (var kind : List.of(UNAVAILABLE, REJECTED, OVERSIZED)) {
            var model = new Scripted().fail(kind);
            var failure = assertThrows(AnalyzerException.class, () -> run(model));
            assertEquals(kind, failure.kind());
            assertEquals(1, model.calls);
        }
    }
}
