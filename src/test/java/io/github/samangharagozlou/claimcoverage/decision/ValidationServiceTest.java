package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.AnalyzerException;
import io.github.samangharagozlou.claimcoverage.llm.Challenge;
import io.github.samangharagozlou.claimcoverage.llm.Challenge.Item;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static io.github.samangharagozlou.claimcoverage.decision.Verdict.Decision.*;
import static io.github.samangharagozlou.claimcoverage.decision.Verdict.PayoutCheck.*;
import static io.github.samangharagozlou.claimcoverage.llm.AnalyzerException.Kind.*;
import static io.github.samangharagozlou.claimcoverage.llm.Challenge.Strength.*;
import static io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Status.APPLIES;
import static org.junit.jupiter.api.Assertions.*;

class ValidationServiceTest {
    private static final ClaimAnalysis COVERED_ANSWER = new Analyses().build();
    private static final ClaimAnalysis EXCLUDED_ANSWER =
            new Analyses().exclusion("4.1", APPLIES, "The insured car was parked").build();
    private static final String P41 = "Article 4.1 - Damage caused deliberately by the insured";
    private static final String P42 = "Article 4.2 - Driving with a blood alcohol level above 0.2";
    private static final String P43 = "Article 4.3 - Use of the car in organised speed contests";

    private static Challenge challenge(Item fourThree) {
        return new Challenge(List.of(
                new Item("4.1", "Nothing suggests intent.", P41, "", NONE),
                new Item("4.2", "The car was parked.", P42, "", NONE),
                fourThree));
    }

    private static final Challenge NO_DOUBT = challenge(new Item("4.3", "No contest mentioned.", P43, "", NONE));
    private static final Challenge STRONG_DOUBT = challenge(
            new Item("4.3", "Parking at a contest venue could count as use in a contest.", P43,
                    "The insured car was parked", STRONG));

    /** Scripted model: replies in order, counts calls per prompt. */
    private static final class Scripted implements ClaimModel {
        final Deque<Supplier<ClaimAnalysis>> analyses = new ArrayDeque<>();
        final Deque<Supplier<Challenge>> challenges = new ArrayDeque<>();
        int analyzeCalls, challengeCalls;

        Scripted then(ClaimAnalysis answer) {
            analyses.add(() -> answer);
            return this;
        }

        Scripted fail(AnalyzerException.Kind kind) {
            analyses.add(() -> {
                throw new AnalyzerException(kind, "scripted " + kind);
            });
            return this;
        }

        Scripted challengedBy(Challenge c) {
            challenges.add(() -> c);
            return this;
        }

        Scripted challengeFails(AnalyzerException.Kind kind) {
            challenges.add(() -> {
                throw new AnalyzerException(kind, "scripted " + kind);
            });
            return this;
        }

        @Override
        public ClaimAnalysis analyze(String policy, String claim) {
            analyzeCalls++;
            var next = analyses.poll();
            if (next == null) throw new AssertionError("unexpected analysis call");
            return next.get();
        }

        @Override
        public Challenge challenge(String policy, String claim) {
            challengeCalls++;
            var next = challenges.poll();
            if (next == null) throw new AssertionError("unexpected challenge call");
            return next.get();
        }
    }

    private static Verdict run(Scripted model) {
        return new ValidationService(model, model, "test-model", "assess-v2", true).validate(Analyses.DOCS);
    }

    @Test
    void payoutThatSurvivesTheChallengeIsCovered() {
        var model = new Scripted().then(COVERED_ANSWER).challengedBy(NO_DOUBT);
        var v = run(model);
        assertEquals(COVERED, v.decision());
        assertEquals(1, model.analyzeCalls);
        assertEquals(1, model.challengeCalls);
        assertEquals(2, v.trace().modelRuns());
        assertEquals(PASSED, v.trace().payoutCheck());
    }

    @Test
    void strongVerifiedDoubtStopsThePayout() {
        var v = run(new Scripted().then(COVERED_ANSWER).challengedBy(STRONG_DOUBT));
        assertEquals(UNCERTAIN, v.decision());
        assertEquals(RAISED_DOUBT, v.trace().payoutCheck());
        assertEquals("4.3", v.applicableExclusions().get(0).article());
        assertEquals("UNCLEAR", v.applicableExclusions().get(0).status());
        assertTrue(v.notes().get(0).contains("second review"));
        assertTrue(v.evidence().stream().anyMatch(e -> e.quote().equals("The insured car was parked")));
        assertTrue(v.requiresReview());
        assertNull(v.deductible());
    }

    @Test
    void strongDoubtWithAnInventedQuoteIsIgnored() {
        var invented = challenge(new Item("4.3", "Racing.", P43, "I was racing on a track", STRONG));
        assertEquals(COVERED, run(new Scripted().then(COVERED_ANSWER).challengedBy(invented)).decision());
    }

    @Test
    void weakDoubtIsIgnored() {
        var weak = challenge(new Item("4.3", "Only if it were a contest.", P43, "The insured car was parked", WEAK));
        assertEquals(COVERED, run(new Scripted().then(COVERED_ANSWER).challengedBy(weak)).decision());
    }

    @Test
    void challengeThatSkipsAnExclusionIsNotAPass() {
        var incomplete = new Challenge(List.of(new Item("4.1", "No intent.", P41, "", NONE)));
        var v = run(new Scripted().then(COVERED_ANSWER).challengedBy(incomplete));
        assertEquals(UNCERTAIN, v.decision());
        assertEquals(Verdict.PayoutCheck.INVALID, v.trace().payoutCheck());
    }

    @Test
    void invalidChallengeIsRetriedOnceThenUncertain() {
        var retried = new Scripted().then(COVERED_ANSWER).challengeFails(AnalyzerException.Kind.INVALID).challengedBy(NO_DOUBT);
        assertEquals(COVERED, run(retried).decision());
        assertEquals(2, retried.challengeCalls);

        var broken = new Scripted().then(COVERED_ANSWER)
                .challengeFails(AnalyzerException.Kind.INVALID).challengeFails(AnalyzerException.Kind.INVALID);
        var v = run(broken);
        assertEquals(UNCERTAIN, v.decision());
        assertEquals(Verdict.PayoutCheck.INVALID, v.trace().payoutCheck());
    }

    @Test
    void challengeOutageIsNotHidden() {
        var model = new Scripted().then(COVERED_ANSWER).challengeFails(UNAVAILABLE);
        assertEquals(UNAVAILABLE, assertThrows(AnalyzerException.class, () -> run(model)).kind());
    }

    @Test
    void denialNeedsNoChallenge() {
        var model = new Scripted().then(EXCLUDED_ANSWER);
        var v = run(model);
        assertEquals(NOT_COVERED, v.decision());
        assertEquals(0, model.challengeCalls);
        assertEquals(NOT_RUN, v.trace().payoutCheck());
    }

    @Test
    void checkCanBeSwitchedOff() {
        var model = new Scripted().then(COVERED_ANSWER);
        var v = new ValidationService(model, model, "m", "p", false).validate(Analyses.DOCS);
        assertEquals(COVERED, v.decision());
        assertEquals(0, model.challengeCalls);
    }

    @Test
    void invalidAnalysisIsRetriedOnce() {
        var model = new Scripted().fail(AnalyzerException.Kind.INVALID).then(EXCLUDED_ANSWER);
        assertEquals(NOT_COVERED, run(model).decision());
        assertEquals(2, model.analyzeCalls);
    }

    @Test
    void invalidAnalysisTwiceGivesUncertainNeverCovered() {
        var model = new Scripted().fail(AnalyzerException.Kind.INVALID).fail(AnalyzerException.Kind.INVALID);
        var v = run(model);
        assertEquals(UNCERTAIN, v.decision());
        assertTrue(v.notes().get(0).contains("could not be validated"));
    }

    @Test
    void analysisOutageIsNotHiddenAndNotRetried() {
        for (var kind : List.of(UNAVAILABLE, REJECTED, OVERSIZED)) {
            var model = new Scripted().fail(kind);
            assertEquals(kind, assertThrows(AnalyzerException.class, () -> run(model)).kind());
            assertEquals(1, model.analyzeCalls);
        }
    }
}
