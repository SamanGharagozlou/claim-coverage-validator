package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Decision.*;
import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;
import static org.junit.jupiter.api.Assertions.*;

class MotorRulesTest {
    private static final String POLICY_TEXT = """
            Policy reference: G42
            Policy period: 29 February 2032 to 31 December 2032
            Deductible: 1,025.25 EUR
            Article 2.8 - Collision damage to the insured vehicle is covered.
            Exclusions:
            7.1 Intentional damage by the policyholder.
            7.2 Participation in races or speed trials.
            7.3 Driving with BAC > 0.4‰ or under the influence of controlled substances.
            7.4 Commercial use without prior written endorsement.
            """;
    private static final String REPORT = """
            Policy reference: G42
            Date of accident: 29 February 2032
            Incident type: Collision
            Damage: Insured vehicle
            """;
    private final DocumentParser parser = new DocumentParser();
    private final CoverageRules rules = new CoverageRules();

    private Assessment assess(String policy, String claim) {
        return rules.assess(parser.policy(new Document("p", POLICY, policy)),
                parser.claim(new Document("c", CLAIM, claim)));
    }

    private Assessment evaluate(String narrative) {
        return assess(POLICY_TEXT, REPORT + narrative);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "I deliberately damaged my vehicle. | 7.1",
            "The policyholder intentionally caused the collision. | 7.1",
            "I participated in a speed trial. | 7.2",
            "I was competing in a race. | 7.2",
            "I was driving under the influence of controlled substances. | 7.3",
            "The driver was impaired by controlled substances. | 7.3",
            "The driver's BAC was 0.40000000000000001‰. | 7.3",
            "I used my car for commercial purposes without prior written endorsement. | 7.4"
    })
    void anEstablishedExclusionOverridesTheGrant(String narrative, String article) {
        var result = evaluate(narrative);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals("Article 2.8", result.applicableCoverage());
        assertEquals(List.of(new Exclusion("Article " + article, Status.APPLIED)), result.applicableExclusions());
        assertNull(result.deductible());
        assertFalse(result.requiresReview());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I did not intentionally damage my car.", "I was not participating in a race.",
            "The driver was not under the influence of drugs.", "No commercial use.",
            "I made paid deliveries with a prior written endorsement.",
            "The other driver was under the influence of drugs.", "The other driver intentionally damaged my car.",
            "The other driver was competing in a race.", "The other driver was making paid deliveries.",
            "Police report: No alcohol or drugs were involved.", "Police report: None",
            "The driver had a BAC of 0.40‰.", "Office: West", "Processing centre: South"})
    void counterexamplesDoNotActivateExclusions(String narrative) {
        var result = evaluate(narrative);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
        assertEquals(new Money(new BigDecimal("1025.25"), "EUR"), result.deductible());
        assertFalse(result.requiresReview());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was making paid deliveries.", "I was at a racing circuit.",
            "Police report: BAC 0.7‰.", "The driver had been drinking.",
            "The driver's BAC was 0.8%.", "The driver's BAC was 0.9‰ at 10:15. The driver's BAC was 0.9‰ at 11:30.",
            "The driver's BAC was 0.8‰. No alcohol was involved.",
            "I was racing. The event was noncompetitive.",
            "I intentionally damaged my car. The damage was accidental.",
            "I was making paid deliveries without written endorsement. Prior written endorsement was granted.",
            "The driver was under the influence of drugs. The drug test was negative.",
            "The driver was allegedly under the influence of drugs.", "The driver was not tested for alcohol.",
            "The driver had a BAC of 0.9 mg/dL.", "I was not racing at the circuit.",
            "The passenger's BAC was 0.8‰.", "The other driver's BAC was 0.9‰. Summary: BAC 0.9‰."})
    void ambiguousOrContradictoryEvidenceIsNotDecisive(String narrative) {
        var result = evaluate(narrative);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(Confidence.LOW, result.confidence());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertTrue(result.applicableExclusions().stream().noneMatch(e -> e.status() == Status.APPLIED));
    }

    @Test
    void unrelatedClausesDoNotImposeGlobalRequirements() {
        String grantOnly = POLICY_TEXT.substring(0, POLICY_TEXT.indexOf("Exclusions"));
        assertEquals(COVERED, assess(grantOnly, REPORT + "I participated in a race.").decision());
        var silent = evaluate("");
        var negative = evaluate("Police report: No alcohol was involved.");
        assertEquals(COVERED, silent.decision());
        assertEquals(COVERED, negative.decision());
        assertNotEquals(silent.notes(), negative.notes());
        assertFalse(silent.notes().contains("BAC 0"));
        assertFalse(negative.notes().contains("BAC 0"));
        assertEquals(NOT_COVERED, assess(POLICY_TEXT, REPORT.replace("29 February", "28 February")).decision());
    }

    @Test
    void unhandledMaterialTermOrExceptionRequiresReviewAndCitation() {
        for (String extra : List.of("Article 9 - Excluded in tunnels.",
                "Additional restriction: No coverage after sunset.",
                "7.6 Driving with BAC > 0.2‰ unless a doctor approves.")) {
            var result = assess(POLICY_TEXT + extra, REPORT);
            assertEquals(UNCERTAIN, result.decision());
            assertTrue(result.evidence().contains(new Evidence("p", POLICY, "unrecognized", extra, 10)));
        }
    }

    @Test
    void comparingOneDriversObservationsDoesNotCombineOtherSubjects() {
        var result = evaluate("The driver's BAC was 0.32‰.\nThe third party's BAC was 1.12‰.");
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals(1, result.evidence().stream().filter(e -> e.field().equals("third-party BAC")).count());
        assertEquals(1, result.evidence().stream().filter(e -> e.field().equals("driver BAC")).count());
    }

    @Test
    void waiverRequiresEachConditionEvenWhenBypassingTheParser() {
        LocalDate day = LocalDate.of(2031, 4, 1);
        var standard = new Money(new BigDecimal("99.00"), "EUR");
        var policy = new Policy("Z", new Period(day, day), standard, "Article 2", null, Map.of(),
                new Waiver("Article 12", true, true), List.of(), List.of());
        for (var missing : List.of(IDENTIFIED, INSURED, NO_FAULT)) {
            var facts = new java.util.HashSet<>(Set.of(IDENTIFIED, INSURED, NO_FAULT));
            facts.remove(missing);
            var claim = new Claim("Z", day, IncidentType.COLLISION, DamagedProperty.INSURED_VEHICLE,
                    Driver.UNKNOWN, List.of(), facts, List.of(), List.of());
            var result = rules.assess(policy, claim);
            assertEquals(COVERED, result.decision());
            assertTrue(result.requiresReview());
            assertNull(result.deductible());
        }
    }

    private static final String SECOND_POLICY = """
            POLICY NUMBER: G42
            Insurance Period: FEBRUARY 29, 2032 through December 31, 2032
            Deductible per claim: EUR 1.025,25
            Article 11 - Coverages
            11.1 Liability for damage caused to third parties.
            11.7 Damage to the insured vehicle resulting from
                 a collision with another vehicle or object.
            11.9 Theft of the insured vehicle.
            Article 12 - Exclusions
            12.1 Damage caused intentionally by the policyholder.
            12.2 Damage sustained during participation in races, speed tests, or other competitive events.
            12.3 Damage occurring while the driver is under the influence of alcohol
                 (blood alcohol content exceeding 0.4‰) or controlled substances.
            12.4 Damage occurring while the vehicle is used for commercial purposes
                 without a written endorsement.
            Special Conditions:
            The deductible is waived when the policyholder is not at fault and
            the responsible third party is identified and insured.
            """;

    @Test
    void narrativeAndNumberedSectionsRetainPhysicalLines() {
        String report = """
                Policy No: G42
                Claimant: Arden Mallow
                Date of Incident: 4th March 2032
                Location: Lantern Square
                Description of incident:
                I was stopped at a red light when another vehicle rear-ended me.
                My car sustained damage to the rear bumper.
                The other driver admitted full responsibility.
                Third party: Finn Linden, insured by Lantern Mutual.
                Police Report: No evidence of alcohol or drug use.
                """;
        var result = assess(SECOND_POLICY.replace("\n", "\r\n"), report);
        assertEquals(COVERED, result.decision(), result.notes());
        assertEquals("Article 11.7", result.applicableCoverage());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), result.deductible());
        assertFalse(result.requiresReview());
        assertTrue(result.evidence().contains(new Evidence("p", POLICY, "Article 11.7",
                "     a collision with another vehicle or object.", 7)));
        assertFalse(result.evidence().stream().anyMatch(e -> e.quote().contains("Arden")));
        var modified = assess(SECOND_POLICY, report.replace("insured by Lantern Mutual", "uninsured"));
        assertEquals(new Money(new BigDecimal("1025.25"), "EUR"), modified.deductible());
    }

    @Test
    void wrappedAlcoholParentheticalUsesActualThresholdAndSubject() {
        String report = REPORT + "I was driving home. A police test measured my blood alcohol level at 0.41‰.\n"
                + "Police report: BAC: 0.410‰.";
        var result = assess(SECOND_POLICY, report);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 12.3", Status.APPLIED)), result.applicableExclusions());
        var changed = assess(SECOND_POLICY.replace("0.4‰", "0.41‰"), report);
        assertEquals(COVERED, changed.decision(), changed.notes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was not competing in a race.", "The other driver was racing.",
            "I was not drunk.", "Police report: Negative for alcohol and drugs.",
            "The policyholder did not intentionally damage the vehicle.",
            "I used my vehicle for private purposes.", "Insurer file code: Paper-95",
            "The third party was making paid deliveries without written endorsement."})
    void negativesAndAdministrativeContextAreNotExclusions(String narrative) {
        var result = evaluate(narrative);
        assertEquals(COVERED, result.decision(), result.notes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving. My BAC was 0.7‰ at 10:10 and my BAC was 0.7‰ at 11:10.",
            "The driver was tested at 10:10 and 11:10 with BAC 0.7‰ and BAC 0.7‰.",
            "I was driving. My BAC was 0.08% and my BAC was 0.8‰.",
            "Police report: The driver's BAC was not 0.84‰.", "The driver's BAC was 0.9‰ yesterday.",
            "The driver was suspected of racing.", "The driver may have had a BAC of 0.88‰.",
            "I was driving. The passenger was under the influence of drugs and I was allegedly impaired.",
            "The driver was drinking but no blood alcohol test was performed."})
    void weakOrSeparateObservationsRequireFollowUp(String narrative) {
        var result = evaluate(narrative);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }

    @Test
    void explicitPermissionCanSupplementCompetitionClauseWithoutRepeatingReasons() {
        var event = REPORT + "I struck a barrier during a noncompetitive track day.";
        var allowed = assess(POLICY_TEXT + "Article 11 - Non-competitive track sessions are permitted.", event);
        assertEquals(COVERED, allowed.decision());
        assertEquals(allowed.notes().indexOf("Article 11"), allowed.notes().lastIndexOf("Article 11"));
        assertEquals(UNCERTAIN, assess(POLICY_TEXT + "Article 11 - Non-competitive track sessions are permitted.\n"
                + "Article 12 - All track sessions are excluded.", event).decision());
    }

    @Test
    void keepDecimalPrecisionAndRejectMalformedCurrency() {
        assertEquals(new Money(new BigDecimal("22.50"), "EUR"),
                assess(POLICY_TEXT.replace("1,025.25 EUR", "€ 22,5"), REPORT).deductible());
        for (String invalid : List.of("123.456 EUR", "EUR 12.33.44", "$99.99", "EUR -95.00", "EUR 1,000,50")) {
            assertEquals(UNCERTAIN, assess(POLICY_TEXT.replace("1,025.25 EUR", invalid), REPORT).decision(), invalid);
        }
    }

    @Test
    void driverBACDoesNotResolveAnUnquantifiedImpairmentClause() {
        String text = POLICY_TEXT.replace("with BAC > 0.4‰", "under the influence of alcohol");
        assertEquals(NOT_COVERED, assess(text, REPORT + "I was driving under the influence of alcohol.").decision());
        assertEquals(UNCERTAIN, assess(text, REPORT + "The driver's BAC was 0.2‰.").decision());
        assertEquals(COVERED, assess(text, REPORT + "The driver was sober.").decision());
    }


    @Test
    void venueAloneDoesNotEstablishParticipationEvenWithAnAllSessionsClause() {
        String policy = POLICY_TEXT.replace("Participation in races or speed trials", "All track sessions are excluded");
        var parking = assess(policy, REPORT + "Location: Circuit parking area");
        assertEquals(UNCERTAIN, parking.decision(), parking.notes());
        assertTrue(parking.notes().contains("session"));
        assertEquals(NOT_COVERED, assess(policy, REPORT + "I was on a recreational track day.").decision());
        assertEquals(COVERED, assess(POLICY_TEXT, REPORT + "I did not participate in a race.").decision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving. My car was not damaged in the collision.",
            "The policyholder was driving. My BAC was 0.2‰. Police summary: BAC not measured.",
            "The driver's BAC was 0.23‰. The passenger's BAC was 0.94‰.",
            "I was driving. My BAC was 0.45‰. Later the reading was disputed.",
            "My insurance covered a commercial vehicle. I was making paid deliveries without written endorsement, but I had prior written endorsement.",
            "The driver was drinking during the collision.",
            "I was at a track day, not racing. I was competing in a speed trial.",
            "Police report: Driver BAC 0.2‰. The driver was possibly impaired by controlled substances.",
            "Driver: Policyholder\nPolice report: BAC 0.6‰, tested person unknown."})
    void doNotResolveContradictionsOrGuessTheSubject(String report) {
        var result = evaluate(report);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.requiresReview());
    }

    @Test
    void factsForASingleIncidentCanSpanDocumentationLines() {
        String policy = POLICY_TEXT.replace("BAC > 0.4‰", "BAC >\n0.4‰");
        String claim = REPORT + "Police report: The driver had a blood alcohol concentration of\n0.77‰.\n"
                + "Police summary: BAC 0.770‰.";
        var result = assess(policy, claim);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertTrue(result.notes().contains("corroborate"));
        for (int line : List.of(5, 6, 7)) {
            assertTrue(result.evidence().stream().anyMatch(e -> e.sourceType() == CLAIM && e.line() == line));
        }
    }

    @Test
    void anUnrelatedPersonsMeasurementDoesNotOverrideExplicitNegative() {
        var result = evaluate("The driver was sober.\nThe other driver's BAC was 0.9‰.");
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.notes().contains("explicitly"));
    }

    @Test
    void endorsementExceptionMustActuallyBeAffirmed() {
        var result = evaluate("I made paid deliveries. I did not have prior written endorsement.");
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        var unknown = evaluate("I made paid deliveries. I applied for prior written endorsement.");
        assertEquals(UNCERTAIN, unknown.decision());
        assertTrue(unknown.notes().contains("endorsement"));
    }


    @Test
    void standaloneAndSummaryReadingsRequireAnAttributionLink() {
        for (String addition : List.of("An unknown person's BAC was 0.78‰.", "A witness had a BAC of 0.78‰.",
                "The driver was not the policyholder.", "Police report: BAC 0.78‰, subject unknown.")) {
            var result = evaluate("I was driving. My BAC was 0.78‰.\n" + addition);
            assertEquals(UNCERTAIN, result.decision(), addition + " " + result.notes());
        }
        var result = evaluate("The driver had a BAC of 0.655‰.\nSummary: BAC 0.6550‰.");
        assertEquals(NOT_COVERED, result.decision());
        assertTrue(result.notes().contains("summary"));
    }

    @Test
    void claimWideExclusionOutranksAnIndependentUnresolvedIssue() {
        var result = evaluate("I was making paid deliveries. I deliberately damaged my vehicle.");
        assertEquals(NOT_COVERED, result.decision());
        assertNull(result.deductible());
        assertTrue(result.applicableExclusions().contains(new Exclusion("Article 7.1", Status.APPLIED)));
        assertTrue(result.applicableExclusions().contains(new Exclusion("Article 7.4", Status.UNRESOLVED)));
    }

    @Test
    void clearUnderLimitDoesNotDismissAnIndependentDrugExclusionInSameArticle() {
        var result = evaluate("The driver's BAC was 0.20‰. The driver was impaired by drugs.");
        assertEquals(NOT_COVERED, result.decision());
        assertEquals(List.of(new Exclusion("Article 7.3", Status.APPLIED)), result.applicableExclusions());
        assertTrue(result.notes().contains("controlled substances"));
    }


    @ParameterizedTest
    @ValueSource(strings = {"I was not involved in a race.", "I did not enter a competition.",
            "I was not making paid deliveries.", "I did not use the car for commercial purposes.",
            "The other driver was drunk and I was sober."})
    void negativeStatementsDoNotDescribeParticipation(String report) {
        var result = evaluate(report);
        assertEquals(COVERED, result.decision(), result.notes());
    }

    @Test
    void distinguishAlcoholEvidenceFromASilentReport() {
        var result = evaluate("I was driving. Police measured my BAC at 0.41‰.");
        assertEquals(NOT_COVERED, result.decision());
        assertTrue(result.notes().contains("first-person"));
        assertTrue(result.notes().contains("policyholder"));
        assertEquals(UNCERTAIN, evaluate("I was driving. The driver was over the alcohol limit.").decision());
        assertEquals(UNCERTAIN, evaluate("The driver was intoxicated during the collision. His BAC was not recorded.").decision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was not in a race.", "I wasn't in a race.", "I was never in a race.",
            "I was not racing in a race.", "I did not take part in a race.",
            "I was not taking part in a race.", "I had never taken part in a race.",
            "I didn't take part in a speed trial.", "I never took part in the competition.",
            "I never participated in a race.", "I was not in a speed trial.", "I didn't enter a time trial."})
    void deniedParticipationCannotTriggerTheCompetitionExclusion(String statement) {
        var result = evaluate(statement);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
        assertFalse(result.requiresReview());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was watching a friend participate in a race.",
            "I watched a friend during a race.",
            "I watched my friend competing in a speed trial.", "I saw another driver take part in a race."})
    void observingAnotherCompetitorDoesNotClassifyMyOwnActivity(String statement) {
        var result = evaluate(statement);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
        assertFalse(result.requiresReview());
        assertEquals(UNCERTAIN, evaluate("I was at a track day. " + statement).decision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was in a race.", "I took part in a race.", "I was taking part in a race.",
            "The policyholder took part in a speed trial.",
            "I watched my friend compete in a race and then took part in a race."})
    void directParticipationStillTriggersTheCompetitionExclusion(String statement) {
        var result = evaluate(statement);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 7.2", Status.APPLIED)), result.applicableExclusions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was not in a race but participated in a race.",
            "I did not take part in a race but entered a speed trial.",
            "I was not taking part in a race. I was racing."})
    void aDenialCannotHideAnotherMentionOfParticipation(String statement) {
        var result = evaluate(statement);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.requiresReview());
        assertEquals(List.of(new Exclusion("Article 7.2", Status.UNRESOLVED)), result.applicableExclusions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Someone was in a race.", "A road was closed during a race."})
    void anUnattributedRaceMentionNeedsEvidenceOfParticipation(String statement) {
        String report = REPORT + statement;
        var result = assess(POLICY_TEXT, report);
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.requiresReview());
        assertEquals(List.of(new Exclusion("Article 7.2", Status.UNRESOLVED)), result.applicableExclusions());
        assertEquals(COVERED, assess(POLICY_TEXT.split("Exclusions:")[0], report).decision());
    }

    @Test
    void competingAndRecreationalUseInOneReportNeedsReview() {
        var result = evaluate("The session was non-competitive but I participated in a race.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
    }

    private Claim parsedReport(String narrative) {
        return parser.claim(new Document("c", CLAIM, REPORT + narrative));
    }

    @ParameterizedTest
    @ValueSource(strings = {"I made a paid delivery.", "I was delivering medical supplies for payment.",
            "The policyholder delivered parcels for pay.", "I was making deliveries for a fee."})
    void paidWorkIsExtractedEvenWhenPermissionAllowsIt(String activity) {
        String statement = activity + " I had a prior written endorsement.";
        var claim = parsedReport(statement);
        assertTrue(claim.facts().containsAll(Set.of(COMMERCIAL, PAID_USE, ENDORSED)), claim.facts().toString());
        assertFalse(claim.has(NO_ENDORSEMENT));
        assertEquals(COVERED, evaluate(statement).decision());
        assertEquals(NOT_COVERED, evaluate(activity + " I had no written endorsement.").decision());
        var pending = evaluate(activity + " The written endorsement was pending.");
        assertEquals(UNCERTAIN, pending.decision());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.UNRESOLVED)), pending.applicableExclusions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I wasn't delivering packages for payment.", "I did not make a paid delivery.",
            "I was not making any paid deliveries.", "I made no paid deliveries.",
            "I delivered parcels without payment.", "I was delivering supplies but not for payment.",
            "I did not deliver packages for payment.", "I didn't make paid deliveries.",
            "I was stopped when the other motorist was delivering goods for payment.",
            "The other driver was delivering groceries for payment.", "At impact the other driver made paid deliveries.",
            "I was waiting for payment for a repair.", "I did not have a written endorsement.",
            "I delivered a parcel and waited for payment for a repair."})
    void noPaidWorkFromNegationAnotherActorOrPaymentAlone(String detail) {
        String statement = detail + " I had no written endorsement.";
        var claim = parsedReport(statement);
        assertFalse(claim.has(COMMERCIAL) || claim.has(PAID_USE) || claim.has(PRIVATE), claim.facts().toString());
        assertEquals(COVERED, evaluate(statement).decision());
    }

    @Test
    void deliveryDenialDoesNotOverrideTaxiUseOrProveAllUsePrivate() {
        var result = evaluate("I was not making paid deliveries. I was carrying paying passengers without written endorsement.");
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(COVERED, evaluate("The other driver made paid deliveries but I did not make paid deliveries. "
                + "I had no written endorsement.").decision());
    }

    @Test
    void conflictingAndUnclearDeliveryEvidenceNeedReviewEvenBesideRecognizedFacts() {
        for (String activity : List.of("I made paid deliveries. I did not make any paid deliveries.",
                "I was delivering parcels, but payment was uncertain.",
                "I was delivering parcels for possible payment.", "I was making deliveries for work.")) {
            var result = evaluate(activity + " I had no written endorsement.");
            assertEquals(UNCERTAIN, result.decision(), result.notes());
            assertTrue(result.requiresReview());
            assertNull(result.deductible());
        }
    }

    private static final String NO_FAULT_REPORT = REPORT + "I was not at fault.\nThird party identified: Yes\n";

    @ParameterizedTest
    @ValueSource(strings = {"The other driver's insurance was not active at impact.",
            "The other driver's policy wasn't valid at the time of the collision.",
            "The other driver's coverage was not in force on the incident date."})
    void aPositiveInsuranceFieldCannotOverrideDisputedValidityAtImpact(String detail) {
        var result = assess(SECOND_POLICY, NO_FAULT_REPORT + "Third party insured: Yes\n" + detail);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.requiresReview(), result.notes());
        assertNull(result.deductible());
        assertTrue(result.notes().contains("insurance"));
        assertTrue(result.evidence().stream().anyMatch(e -> e.sourceType() == CLAIM && e.quote().equals(detail)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Third party: identified, insured by Northwind, but the policy expired before impact.",
            "Third party: identified, insured by Northwind, but replacement cover is unknown.",
            "Third party: identified, insured by Northwind, policy expired.",
            "The other driver was previously insured by Northwind.",
            "The other driver's policy wasn't valid at impact.",
            "The other driver was insured with Northwind but the policy lapsed before the collision.",
            "The other driver was insured by Northwind, but I do not know whether coverage was active.",
            "The other driver was insured by Northwind, but validity at impact is uncertain.",
            "Third party: identified, insured with Northwind but the policy was not active at impact.",
            "Third party: identified, insured with Northwind, subject to a validity check.",
            "The other driver was insured with Northwind but only after the accident.",
            "Third party: identified, insured with Northwind, but validity has not been verified.",
            "Third party: identified, policy expired before impact, replacement policy active after the collision.",
            "Third party: identified, insured by Northwind, but cover ended before impact and replacement is pending."})
    void insuranceHistoryAloneDoesNotResolveCurrentCover(String detail) {
        var result = assess(SECOND_POLICY, NO_FAULT_REPORT + detail);
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.requiresReview(), result.notes());
        assertNull(result.deductible());
        assertTrue(result.notes().contains("insurance"));
        assertTrue(result.evidence().stream().anyMatch(e -> e.sourceType() == CLAIM && e.quote().equals(detail)));
        var simpler = assess(SECOND_POLICY.replace("identified and insured", "identified"), NO_FAULT_REPORT + detail);
        assertEquals(COVERED, simpler.decision());
        assertFalse(simpler.requiresReview());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), simpler.deductible());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Third party: identified, insured with Northwind, active at impact and expired later.",
            "The other driver was insured with Northwind and the policy expired after the collision.",
            "Third party: identified, old policy expired before impact but a replacement policy was active at impact.",
            "Third party: identified, old policy was not active at impact but replacement cover was valid at impact.",
            "The other driver had a replacement policy in force at the time of the accident.",
            "The other driver was identified and insured."})
    void validInsuranceAtImpactPermitsWaiver(String detail) {
        var result = assess(SECOND_POLICY, NO_FAULT_REPORT + detail);
        assertEquals(COVERED, result.decision(), result.notes());
        assertFalse(result.requiresReview(), result.notes());
        assertEquals(new Money(new BigDecimal("0.00"), "EUR"), result.deductible());
    }

    @ParameterizedTest
    @ValueSource(strings = {"The other driver was insured by Northwind but the policy expired before impact "
            + "and the driver had no other insurance.", "Third party: identified, no insurance at impact.",
            "The other driver was uninsured at the time of the collision.",
            "The other driver was not insured at impact.",
            "The other driver wasn't insured at impact.",
            "Third party: identified, formerly insured with Northwind but no current insurance."})
    void confirmedAbsenceOfCurrentInsuranceRetainsDeductible(String detail) {
        var result = assess(SECOND_POLICY, NO_FAULT_REPORT + detail);
        assertEquals(COVERED, result.decision(), result.notes());
        assertFalse(result.requiresReview(), result.notes());
        assertEquals(new Money(new BigDecimal("1025.25"), "EUR"), result.deductible());
    }

    @Test
    void commercialTripAndPossiblePaymentDoNotProveHireForReward() {
        String hireOnly = POLICY_TEXT.replace("Commercial use", "Hire or reward");
        var result = assess(hireOnly, REPORT + "I used my vehicle for commercial purposes. "
                + "I was delivering supplies for possible payment. I had no written endorsement.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.UNRESOLVED)), result.applicableExclusions());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "I was not carrying paying passengers.",
            "I wasn't operating a taxi service.",
            "I was not using my vehicle for hire.",
            "I didn't use the car for hire or reward.",
            "My car was not being used for hire.",
            "I was not using the car for commercial purposes.",
            "I made paid deliveries last year.",
            "I previously carried paying passengers.",
            "I used to operate a taxi service."
    })
    void onlyCommercialUseOnThisTripCanExcludeTheClaim(String context) {
        var result = evaluate(context + " I had no written endorsement.");
        assertEquals(COVERED, result.decision(), result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was using my vehicle for hire.",
            "I was not using my car for hire but was making paid deliveries."})
    void affirmativePaidUseStillRequiresPermission(String activity) {
        var result = evaluate(activity + " I had no written endorsement.");
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.APPLIED)), result.applicableExclusions());
    }

    @Test
    void separateCurrentCommercialUseStillControls() {
        var result = evaluate("I made paid deliveries last year. At impact I was carrying paying passengers. "
                + "I had no written endorsement.");
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.APPLIED)), result.applicableExclusions());
    }

    @Test
    void pastEndorsementDoesNotProveCurrentPermission() {
        var result = evaluate("I had prior written endorsement last year. I was making paid deliveries at impact.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertTrue(result.requiresReview());
    }

    @Test
    void mixedTimeReferencesReferOnlyTheRelevantClause() {
        var result = evaluate("I made paid deliveries last year and still do. I had no written endorsement.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.UNRESOLVED)), result.applicableExclusions());
        assertTrue(result.requiresReview());
    }

    @Test
    void repeatedInvalidDatesPreserveTheTwoDistinctProblemsOnceEach() {
        var result = evaluate("Incident date: 2032-04-31\nIncident date: 2032-02-30");
        assertEquals(UNCERTAIN, result.decision());
        assertEquals("Review required. Verify invalid incident date, duplicate or conflicting incident date.",
                result.notes());
        assertTrue(result.applicableExclusions().isEmpty());
        assertEquals(3L, result.evidence().stream().filter(e -> e.field().equals("incident date")).count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"The driver was never under the influence of drugs.",
            "I was not driving under the influence of controlled substances.",
            "The driver wasn't impaired by drugs.", "The driver was never intoxicated."})
    void explicitNegationDoesNotEstablishImpairment(String statement) {
        var complete = evaluate(statement);
        assertEquals(COVERED, complete.decision(), complete.notes());
        String incomplete = REPORT.replace("Date of accident: 29 February 2032\n", "") + statement;
        var result = assess(POLICY_TEXT, incomplete);
        assertEquals(UNCERTAIN, result.decision());
        assertTrue(result.applicableExclusions().isEmpty());
        assertEquals("Review required. Verify missing incident date.", result.notes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"The driver denied being under the influence of drugs.",
            "The driver was not found to be under the influence of drugs.",
            "The driver denies being impaired by controlled substances."})
    void reportedDenialRequiresClarificationWithoutAssertingImpairment(String statement) {
        var result = evaluate(statement);
        assertEquals(UNCERTAIN, result.decision());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertTrue(result.applicableExclusions().isEmpty());
        assertTrue(result.notes().contains("impairment"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Drug test: Not positive", "Alcohol test: Not positive"})
    void unclearScreenIsNotAPositiveFinding(String statement) {
        var result = evaluate(statement);
        assertEquals(UNCERTAIN, result.decision());
        assertTrue(result.requiresReview());
        assertTrue(result.applicableExclusions().isEmpty());
        assertTrue(result.notes().contains("test result"));
    }

    @Test
    void oppositeStatementsInOneClauseCannotCancelEachOther() {
        var result = evaluate("The driver was never impaired by drugs but was under the influence of drugs.");
        assertEquals(UNCERTAIN, result.decision());
        assertTrue(result.requiresReview());
        assertEquals(List.of(new Exclusion("Article 7.3", Status.UNRESOLVED)), result.applicableExclusions());
    }

    @Test
    void negatingDrugImpairmentDoesNotHideAnIndependentAlcoholReading() {
        var result = evaluate("The driver was never impaired by drugs. The driver's BAC was 0.81‰.");
        assertEquals(NOT_COVERED, result.decision());
        assertTrue(result.notes().contains("0.81"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving paying passengers at impact.", "I was driving riders for money.",
            "I transported customers for a fee.", "I was carrying a fare-paying passenger.",
            "I drove a passenger who paid me for this trip.", "I drove commuters for cash."})
    void paidTransportAndPermissionAreSeparateQuestions(String statement) {
        var open = evaluate(statement);
        assertEquals(UNCERTAIN, open.decision(), open.notes());
        assertEquals(List.of(new Exclusion("Article 7.4", Status.UNRESOLVED)), open.applicableExclusions());
        assertEquals(NOT_COVERED, evaluate(statement + " I had no written endorsement.").decision());
        assertEquals(COVERED, evaluate(statement + " I had prior written endorsement.").decision());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I was driving a passenger for free.", "I was driving when my passenger paid for lunch.",
            "I was driving to work when a paying passenger entered the other vehicle.",
            "I was not driving passengers for money.", "I never drove passengers for cash.",
            "The other driver was transporting paying customers.", "I drove passengers for cash last year.",
            "A witness said the other driver was driving paying passengers.",
            "I was driving when the other motorist intentionally damaged my vehicle.",
            "I was driving but was not under the influence of a controlled substance.",
            "I was driving near a motor race.", "I was driving in a race support vehicle.",
            "I was driving with a passenger who was impaired by a controlled substance.",
            "I was driving with a passenger under the influence of drugs.",
            "I was driving when my passenger admitted being impaired by drugs.",
            "I was driving a passenger without compensation.", "I used to transport paying passengers.",
            "I was driving a passenger who handed money to a friend.",
            "I was driving and I did not smash my own car deliberately.",
            "I was not driving in a race."})
    void unrelatedOrClearedActivityDoesNotTriggerAnExclusion(String text) {
        var result = evaluate(text + " I had no written endorsement.");
        assertEquals(COVERED, result.decision(), result.notes());
        assertFalse(result.requiresReview());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "I was driving when I damaged my vehicle on purpose. | 7.1",
            "I was driving and deliberately smashed my own car into a gate. | 7.1",
            "I was driving as a competitor in a timed motor race. | 7.2",
            "I was driving in a race to win a prize. | 7.2",
            "I was driving while impaired by a controlled substance. | 7.3",
            "I was driving while under the influence of a controlled substance. | 7.3"})
    void driverIdentityDoesNotMaskAnotherFact(String text, String article) {
        var result = evaluate(text);
        assertEquals(NOT_COVERED, result.decision(), result.notes());
        assertEquals(List.of(new Exclusion("Article " + article, Status.APPLIED)), result.applicableExclusions());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "I was driving when a witness alleged I intentionally damaged my car. | 7.1",
            "I was driving and the damage may have been deliberate. | 7.1",
            "A witness claimed I was competing in a race. | 7.2",
            "I was driving as a possible competitor. | 7.2",
            "The other driver said I was impaired by drugs. | 7.3",
            "I was driving when a witness alleged I was carrying paying passengers. | 7.4",
            "The other driver said I was carrying paying passengers. | 7.4",
            "I was driving a friend who shared the petrol costs. | 7.4",
            "I was driving a passenger whose fare was disputed. | 7.4",
            "A witness alleged I was intoxicated. | 7.3",
            "I was driving under the effects of narcotics. | 7.3",
            "I was driving two clients in exchange for tips. | 7.4",
            "I was driving and my passenger gave me cash for the ride. | 7.4"})
    void unresolvedConductIsLinkedToTheRelevantClause(String statement, String article) {
        var result = evaluate(statement + " I had no written endorsement.");
        assertEquals(UNCERTAIN, result.decision(), result.notes());
        assertEquals(Confidence.LOW, result.confidence());
        assertTrue(result.requiresReview());
        assertNull(result.deductible());
        assertEquals(List.of(new Exclusion("Article " + article, Status.UNRESOLVED)), result.applicableExclusions());
        assertTrue(result.notes().contains("line 5"), result.notes());
    }

    @Test
    void concernOnlyMattersUnderAnApplicableClauseAndDoesNotEraseIndependentEvidence() {
        String report = "A witness alleged I intentionally damaged my car.";
        assertEquals(COVERED, assess(POLICY_TEXT.replace("7.1 Intentional damage by the policyholder.", ""),
                REPORT + report).decision());
        var result = evaluate(report + " I was competing in a race.");
        assertEquals(NOT_COVERED, result.decision());
        assertTrue(result.applicableExclusions().contains(new Exclusion("Article 7.2", Status.APPLIED)));
        assertFalse(result.applicableExclusions().contains(new Exclusion("Article 7.1", Status.APPLIED)));
    }

    @Test
    void transportingAPassengerDoesNotMakeTheInsuredANonDriver() {
        var claim = parser.claim(new Document("c", CLAIM, REPORT + "I was driving a passenger for free."));
        assertTrue(claim.has(FIRST_PERSON_DRIVER));
        assertFalse(claim.has(NON_DRIVER));
        assertEquals(NOT_COVERED, evaluate("I was driving a passenger while impaired by drugs.").decision());
    }
}
