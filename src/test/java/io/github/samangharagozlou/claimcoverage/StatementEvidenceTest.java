package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;
import static org.junit.jupiter.api.Assertions.*;

class StatementEvidenceTest {
    private static final String HEADER = NarrativeTrial.HEADER + "Driver: Policyholder\n";
    private static final String INTENT = "I planned to destroy my van by steering into a fence.";
    private static final String RACE = "We were racing to see which car would arrive first.";
    private static final String UNKNOWN = "An unusual arrangement affected this journey.";
    private final DocumentParser parser = new DocumentParser();
    private final CoverageRules.Policy policy;
    StatementEvidenceTest() throws Exception {
        policy = parser.policy(new Document("policy", Source.POLICY,
                Files.readString(Path.of("examples/motor/policy.txt"))));
    }

    private Assessment check(String body, Finding... findings) {
        var doc = new Document("report", Source.CLAIM, HEADER + body + "\nThird party identified: No\n");
        var claim = parser.claim(doc);
        var base = new CoverageRules().assess(policy, claim);
        if (findings.length == 0) return base;
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        var result = new ClaimReview(lines -> {
            assertTrue(called.compareAndSet(false, true));
            return List.of(findings);
        }, Set.of(ClaimReview.digest(doc.text())), Profile.NARRATIVE).apply(doc, policy, claim, base);
        assertTrue(called.get());
        return result;
    }

    private void unresolved(Assessment a, String clause) {
        assertEquals(UNCERTAIN, a.decision(), a.notes());
        assertTrue(a.requiresReview());
        assertEquals(Confidence.LOW, a.confidence());
        assertNull(a.deductible());
        assertEquals(List.of(new Exclusion(clause, Status.UNRESOLVED)), a.applicableExclusions(), a.notes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "I was driving. ", "I was driving.\n", "It was raining. ", "It was dark; ",
            "It was snowing!\n", "I was driving. It was dry. "})
    void incidentalStatementsCannotClearAMaterialGap(String prefix) {
        for (String line : List.of(UNKNOWN, INTENT, RACE, "I wanted the van wrecked and drove into a post.",
                "My plan was to put the van out of action by crashing into a wall.")) {
            var a = check(prefix + line);
            assertEquals(UNCERTAIN, a.decision(), prefix + line);
            assertTrue(a.requiresReview());
            assertNull(a.deductible());
            assertTrue(a.evidence().stream().anyMatch(e -> e.sourceType() == Source.CLAIM
                    && e.line() == 6 + prefix.chars().filter(c -> c == '\n').count()
                    && e.quote().equals((prefix + line).lines().toList().getLast())));
        }
    }

    @Test
    void laterFactsSurviveAnUnrecognizedStatement() {
        for (String body : List.of(UNKNOWN + " " + RACE, RACE + " " + UNKNOWN, UNKNOWN + "\n" + RACE)) {
            var a = check(body);
            unresolved(a, "Article 8.2");
            assertTrue(a.notes().contains("unsupported CLAIM line 6"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"I planned to destroy my truck by ramming a wall.",
            "I wanted my vehicle ruined so I steered into a wall.",
            "I intended to wreck the car against a post.",
            "My aim was to write off the car in the collision."})
    void indirectIntentOnlyAsksAQuestion(String line) {
        unresolved(check(line), "Article 8.1");
        unresolved(check(line, new Finding(Topic.INTENTIONAL_DAMAGE, Actor.DRIVER, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line)), "Article 8.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"I entered a series of timed laps and spun on a bend.",
            "We were racing to see which car would arrive first.",
            "I bet my colleague I could get to the crossing first and we set off to win."})
    void informalAndTimedCompetitionAreQuestions(String line) {
        unresolved(check(line), "Article 8.2");
        unresolved(check(line, new Finding(Topic.RACE_PARTICIPATION, Actor.DRIVER, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line)), "Article 8.2");
    }

    @Test
    void completedEventDoesNotDescribeTheCurrentTrip() {
        String line = "I competed in rallies several years back. I was driving to work today.";
        var f = new Finding(Topic.RACE_PARTICIPATION, Actor.DRIVER, Polarity.AFFIRMED,
                Time.BEFORE_INCIDENT, 6, line);
        assertEquals(COVERED, check(line, f).decision());
        assertThrows(ReviewFailure.class, () -> check(line, new Finding(f.topic(), f.actor(),
                f.polarity(), Time.AT_INCIDENT, 6, line)));
        unresolved(check(line + " " + RACE), "Article 8.2");
    }

    @Test
    void attributeConductToTheMotoristWhoActed() {
        String line = "I was stationary when an angry motorist rammed my door on purpose.";
        var f = new Finding(Topic.INTENTIONAL_DAMAGE, Actor.THIRD_PARTY, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line);
        assertEquals(COVERED, check(line, f).decision());
        assertThrows(ReviewFailure.class, () -> check(line, new Finding(f.topic(), Actor.DRIVER,
                f.polarity(), f.time(), 6, line)));
        unresolved(check(line + " " + INTENT), "Article 8.1");
    }

    @Test
    void intendedManeuverDoesNotEstablishIntendedDamage() {
        String line = "I meant to turn into a bay but misjudged the distance and scraped a post.";
        assertEquals(COVERED, check(line).decision());
        assertThrows(ReviewFailure.class, () -> check(line, new Finding(Topic.INTENTIONAL_DAMAGE,
                Actor.DRIVER, Polarity.AFFIRMED, Time.AT_INCIDENT, 6, line)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"The other driver, Mira Vale, showed me her insurance certificate.",
            "The other driver gave me his details and said he would confirm who insures the vehicle."})
    void pendingInsuranceDoesNotAuthorizeWaiverOrDisclosure(String pending) {
        String confirmed = "Third party insured: Yes";
        for (String details : List.of(pending, confirmed + "\n" + pending, pending + "\n" + confirmed)) {
            var doc = new Document("report", Source.CLAIM, HEADER
                    + "I was not at fault.\nThird party identified: Yes\n" + details + "\n");
            var claim = parser.claim(doc);
            var result = new CoverageRules().assess(policy, claim);
            assertEquals(COVERED, result.decision(), result.notes());
            assertNull(result.deductible());
            assertTrue(result.requiresReview());
            assertTrue(result.notes().contains("third-party insurance"));
            assertTrue(result.evidence().stream().anyMatch(e -> e.quote().equals(pending)));
            for (var profile : Profile.values()) {
                var selected = ReviewEvidence.select(doc, claim, true, true, profile);
                assertTrue(selected.passages().stream().noneMatch(p -> p.text().contains(pending)));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "I was driving to beat my friend's lap time.",
            "I was driving against the clock to set the fastest lap.",
            "I was driving to improve my lap record.",
            "I was driving in a contest to find out who could reach the harbour first.",
            "I was driving in a speed contest when I lost control.",
            "I was driving and I entered a contest to see which vehicle would finish first."})
    void drivingDoesNotClearACompetitiveObjective(String line) {
        unresolved(check(line), "Article 8.2");
        unresolved(check(line, new Finding(Topic.RACE_PARTICIPATION, Actor.DRIVER, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line)), "Article 8.2");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "I was driving and I wanted to shatter my windscreen on a post.",
            "I was driving and I planned to break the side mirror against a gate.",
            "I was driving and I tried to crack my headlamp on the wall."})
    void deliberateDamageToAPartRequiresReview(String line) {
        unresolved(check(line), "Article 8.1");
        unresolved(check(line, new Finding(Topic.INTENTIONAL_DAMAGE, Actor.DRIVER, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line)), "Article 8.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving when another driver deliberately crashed into my door.",
            "I was driving as the other motorist intentionally rammed my car."})
    void deliberateActionByAnotherMotoristKeepsItsActor(String line) {
        var other = new Finding(Topic.INTENTIONAL_DAMAGE, Actor.THIRD_PARTY, Polarity.AFFIRMED,
                Time.AT_INCIDENT, 6, line);
        var base = check(line);
        assertEquals(COVERED, base.decision());
        assertFalse(base.requiresReview());
        assertEquals(base, check(line, other));
        assertThrows(ReviewFailure.class, () -> check(line, new Finding(other.topic(), Actor.DRIVER,
                other.polarity(), other.time(), 6, line)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "I was driving home from a cooking contest.",
            "I was driving and I wanted to break my journey for lunch.",
            "I was driving and I wanted to shatter the stereotype.",
            "I was driving and I did not try to beat my best lap time.",
            "I was driving yesterday to beat my own lap time.",
            "The other driver was trying to beat my lap time.",
            "I was driving past a speed contest on my commute.",
            "I was driving and I wanted to avoid breaking my mirror.",
            "I was driving to beat the traffic."})
    void contextAloneDoesNotEstablishConduct(String line) {
        var a = check(line);
        assertEquals(COVERED, a.decision(), a.notes());
        assertFalse(a.requiresReview());
        assertTrue(a.applicableExclusions().isEmpty());
    }

    @Test
    void damageHasToBeTheGoal() {
        for (String line : List.of("I was driving and I wanted to break my journey.",
                "I was driving and I wanted to shatter a record.",
                "I was driving and I tried to avoid a shattered windscreen.")) {
            var f = new Finding(Topic.INTENTIONAL_DAMAGE, Actor.DRIVER, Polarity.AFFIRMED,
                    Time.AT_INCIDENT, 6, line);
            assertThrows(ReviewFailure.class, () -> check(line, f));
        }
    }
}
