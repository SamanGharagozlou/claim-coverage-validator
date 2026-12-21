package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.*;

final class ClaimParser {
    private static final String OTHER = "(?:third[- ]party(?: driver)?|other (?:driver|party|motorist))";
    private static final String OWN = "(?:(?:my|our|insured|policyholder's) (?:vehicle|car)|the insured vehicle)";
    private static final Pattern MEASUREMENT = pattern("\\b(?:bac|blood alcohol (?:level|concentration|content)"
            + "(?: \\(bac\\))?)(?: (?:reading|level))? *(?:(?:was|of|at|is|measured at|recorded at|:|=) *)?"
            + "(" + DECIMAL + ") *(" + UNIT + ")?(?![\\d\\p{L}]|[.,]\\d)");
    private static final String DRUG_EFFECT = "(?:under the influence of|impaired by) (?:drugs|(?:a )?controlled substances?)";
    private static final Pattern QUALIFIED_IMPAIRMENT = pattern(
            "\\b(?:(?<reported>denied being|denies being|not found to be)|not|never|wasn't|weren't|isn't|aren't)"
            + " (?:driving )?(?:(?<drug>" + DRUG_EFFECT + ")|under the influence of alcohol|intoxicated|drunk)\\b");
    private static final Pattern TIME = pattern("\\b(?:[01]?\\d|2[0-3]):[0-5]\\d\\b");
    private static final Pattern SCREEN = pattern("^(alcohol|drug)\\b([^:]{0,40}): *(.*)");
    private static final Pattern INTENTIONAL_DAMAGE = pattern("\\b(?:(?:i|(?:the )?policyholder) "
            + "(?:intentionally|deliberately|purposely) (?:damaged|crashed|hit|caused|smashed|rammed)"
            + "|i was driving and (?:deliberately|intentionally) (?:smashed|rammed|crashed|hit|damaged)"
            + "|i (?:damaged|crashed|smashed|rammed) (?:my|our|the) (?:own )?(?:car|vehicle) on purpose"
            + "|damage was intentionally caused by the policyholder)\\b");
    private static final Pattern DELIVERY = pattern("\\b(?:paid deliver(?:y|ies)|"
            + "(?:deliver(?:ed|ing)?(?: (?!and |but |not |without )[\\p{L}-]+){0,4}|deliveries|delivery) "
            + "(?:for|((?:but )?not for|without)) (?:pay|payment|a fee|money))\\b");
    private static final Pattern DELIVERY_DENIAL = pattern("(?:\\b(?:not|never|no|without)|n't) "
            + "(?:(?:make|making|do|doing|perform|performing) )?(?:(?:a|any) )?$");
    private static final Pattern DELIVERY_QUESTION = pattern("\\bdeliver(?:ed|ing|y|ies)?\\b[^.;]{0,60}?"
            + "(?: for (?:work|possible payment|compensation)|(?:payment|pay) (?:was |is )?"
            + "(?:unclear|uncertain|unknown|unconfirmed|disputed))\\b");
    private static final Pattern FORMER_USE = pattern(
            "\\b(?:previously|formerly|used to|last (?:week|month|year))\\b");
    private static final Pattern USE_SUBJECT = pattern(
            "\\b(?:paid|paying|payment|money|cash|fare|fee|commercial|taxi|hire|reward|deliver\\w*|endorsement)\\b");
    private static final Pattern DENIED_SERVICE = pattern(
            "\\b(?:not|never|wasn't|weren't|didn't) (?:carry(?:ing)? paying passengers"
            + "|(?:operate|operating|run|running|providing) (?:a )?taxi service"
            + "|(?:(?:use|used|using) (?:the |my |our )?(?:vehicle|car)|(?:being )?used) for hire(?: or reward)?)\\b");
    private static final String CONTEST = "(?:an? |the )?(?:(?:timed )?(?:motor )?race"
            + "(?! (?:support|convoy|marshal|official|spectator|track|course|venue|car|vehicle|team)\\b)"
            + "|(?:speed|time) trial|competitive event|competition|racing competition)";
    private static final String ENTRY = "(?:(?:participat(?:e|ed|ing)|compet(?:e|ed|ing)|rac(?:e|ed|ing)"
            + "|(?:take|takes|taking|taken|took) part|involved) in |enter(?:ed|ing)? )";
    private static final Pattern DENIED_EVENT = pattern(
            "\\b(?:non[- ]?competitive|no racing|no competition|without competition"
            + "|(?:not|never|wasn't|weren't|didn't) (?:(?:" + ENTRY + "|(?:driving )?in )?" + CONTEST + "|competitive|racing))\\b");
    private static final Pattern OBSERVED_EVENT = pattern(
            "\\b(?:watch(?:ed|ing)?|saw|seeing) (?:(?:a|my) friend|another driver|(?:the )?" + OTHER + ") "
            + "(?:" + ENTRY + "|in |during )" + CONTEST + "\\b");
    private static final Pattern PARTICIPATION = pattern(
            "\\b(?:(?:(?:i|(?:the )?policyholder|the driver) (?:was |am |had |have )?"
            + "|(?:and|but) (?:then )?|while )(?:" + ENTRY + "|in )" + CONTEST
            + "|i was driving (?:as a competitor )?in " + CONTEST
            + "|i was racing|the event was competitive)\\b");
    private static final Pattern COLLISION_DURING_EVENT = pattern(
            "\\b(?:i|the driver|the policyholder) (?:collided|crashed|struck|hit|lost control)"
            + "(?: [\\p{L}-]+){0,5} during " + CONTEST + "\\b");
    private static final Pattern EVENT_REFERENCE = pattern("\\b(?:in |during |enter(?:ed|ing)? )" + CONTEST + "\\b");
    private static final String INCIDENT = "(?:the )?(?:impact|accident|collision|incident)";
    private static final String AT_INCIDENT = " (?:at (?:the time of )?|on )" + INCIDENT + "\\b";
    private static final Pattern INACTIVE_AT_INCIDENT = pattern(
            "\\b(?:not (?:active|valid|in force)|inactive|invalid)" + AT_INCIDENT);
    private static final Pattern ACTIVE_REPLACEMENT = pattern(
            "\\breplacement (?:policy|cover(?:age)?|insurance) (?:was |is )?(?:active|valid|in force)"
            + "(?:$|" + AT_INCIDENT + ")");
    private static final Pattern OTHER_INSURANCE = pattern("\\b" + OTHER + "(?:'s)? "
            + "(?:(?:was|is|wasn't|isn't|has been|had|has|provided|previously|formerly|a|the|not|no|valid|proof of|"
            + "identified and|replacement) ){0,6}"
            + "(?:insured|uninsured|insurance|policy|cover(?:age)?)\\b");
    private static final Pattern FIELD = pattern("^(?:description(?: of (?:incident|accident|the incident))?|"
            + "narrative|accident description|incident description|statement|police (?:report|observation|summary|findings)|"
            + "summary|details|circumstances|additional information|observations): *");
    private final List<ExclusionSignal> signals = new ArrayList<>();
    private final Set<Fact> facts = EnumSet.noneOf(Fact.class);
    private final List<Reading> readings = new ArrayList<>();
    private IncidentType type = IncidentType.UNKNOWN;
    private DamagedProperty damage = DamagedProperty.UNKNOWN;
    private Driver driver = Driver.UNKNOWN;
    private boolean driverField;
    private boolean typeField;
    private boolean damageField;
    private final DriverIdentification identification = new DriverIdentification();
    private boolean claimsBoth;
    private boolean vehicleOnly;
    private final DeliveryEvidence delivery = new DeliveryEvidence();

    Claim parse(Lines lines, String reference, LocalDate incident) {
        for (Passage p : lines.passages()) read(lines, p);
        delivery.resolve(incident, facts, signals);
        if ((vehicleOnly && facts.contains(BELONGINGS)) || (claimsBoth && !facts.contains(BELONGINGS))) {
            lines.issues.add("verify the scope of claimed losses");
        }
        return new Claim(reference, incident, type, damage, driver, readings, facts, lines.evidence, lines.issues, signals);
    }

    private void read(Lines lines, Passage p) {
        String text = p.text().toLowerCase(Locale.ROOT).replaceFirst("^[-*•] ", "").replaceFirst("[.;]$", "");
        if (text.matches("claim details|incident details|general information|police report|description|narrative")) return;
        var screen = SCREEN.matcher(text);
        if (text.matches("police report: (?:yes|no|filed|available|not filed|none)\\b.*")
                && !text.matches(".*\\b(?:bac|alcohol|drug|drugs|collision|driver|fault|impairment)\\b.*")) return;
        if (text.startsWith("incident type:") || text.startsWith("type of incident:")) {
            if (typeField) lines.issues.add("duplicate or conflicting incident type");
            typeField = true;
            if (text.matches(".*: (?:rear[- ]end |single[- ]vehicle |motor vehicle )?collision")) {
                type = IncidentType.COLLISION;
                if (text.contains("single")) {
                    facts.add(SINGLE_VEHICLE);
                    facts.add(NO_THIRD_PARTY);
                }
                lines.cite(p, "incident type");
                return;
            }
        } else if (text.startsWith("driver:")) {
            if (driverField) lines.issues.add("duplicate or conflicting driver");
            driverField = true;
            if (text.matches("driver: (?:the )?policyholder")) {
                driver = Driver.POLICYHOLDER;
                lines.cite(p, "policyholder as driver");
                return;
            }
            driver = Driver.THIRD_PARTY;
        } else if (text.matches("estimated damage: .*\\b(?:bumper|fender|door|hood|panel|bodywork|axle|suspension|"
                + "engine|wheel|windscreen|windshield|trunk|rear|front)\\b.*")
                && !text.matches(".*\\b(?:third|other|another|injury|liability|belongings|no|not|none)\\b.*")) {
            damage = DamagedProperty.INSURED_VEHICLE;
            lines.cite(p, "vehicle damage estimate");
            return;
        } else if (text.matches("(?:damage|damage claimed|losses claimed|claimed losses|claim for|damage description):.*")) {
            if (damageField) lines.issues.add("duplicate or conflicting damage");
            damageField = true;
            String value = text.substring(text.indexOf(':') + 1).strip();
            if (value.matches("(?:damage to )?(?:the )?" + OWN + " (?:and|\\+) personal (?:belongings|effects|items)")) {
                facts.add(BELONGINGS);
            } else if (!value.matches("(?:(?:front|rear|left|right) )?(?:(?:bumper|door|bodywork|damage|end damage) "
                    + "(?:of|to) )?(?:the )?" + OWN + "(?: damage)?")) {
                lines.unsupported(p);
                return;
            }
            damage = DamagedProperty.INSURED_VEHICLE;
            lines.cite(p, "damage");
            return;
        } else if (text.matches("third[- ]party (?:insured|identified): (?:yes|no|unknown|unconfirmed)")) {
            facts.add(THIRD_PARTY);
            boolean insurance = text.contains("insured:");
            if (text.endsWith("yes")) facts.add(insurance ? INSURED : IDENTIFIED);
            if (text.endsWith("no")) facts.add(insurance ? UNINSURED : UNIDENTIFIED);
            lines.cite(p, insurance ? "third-party insurance" : "third-party identification");
            return;
        } else if (text.matches("third[- ]party: (?:none|no|not involved|n/a)(?: involved)?")) {
            facts.add(NO_THIRD_PARTY);
            lines.cite(p, "third-party involvement");
            return;
        } else if (text.matches("third[- ]party(?: name)?: .+")) {
            facts.add(THIRD_PARTY);
            String party = text.substring(text.indexOf(':') + 1).strip();
            String identity = party.split(",", 2)[0].strip();
            if (party.matches(".*\\b(?:unidentified|not identified)\\b.*")) facts.add(UNIDENTIFIED);
            else if (party.matches(".*\\bidentified\\b.*")
                    || identity.matches("[\\p{L}'-]+(?: [\\p{L}'-]+)+")
                    && !identity.matches(".*\\b(?:unknown|anonymous|driver|motorist|insurance|insured|uninsured|not|none)\\b.*")) {
                facts.add(IDENTIFIED);
            }
            insuranceAtIncident(party);
            lines.cite(p, "third-party identification");
            return;
        } else {
            int before = readings.size();
            boolean recognized = false;
            boolean summary = text.matches("(?:(?:police )?summary|police report):.*") || screen.matches();
            if (screen.matches()) {
                boolean drug = screen.group(1).equals("drug");
                String outcome = screen.group(3);
                text = (screen.group(2) + " " + outcome).strip();
                if (subject(screen.group(2), true) == Subject.THIRD_PARTY) {
                    recognized = true;
                } else if (outcome.matches("(?:no|none|negative|not detected)\\b.*")) {
                    facts.add(drug ? NO_DRUGS : NO_ALCOHOL);
                    recognized = true;
                } else if (outcome.matches(".*\\b(?:not|never) positive\\b.*")) {
                    lines.issues.add(drug ? "the drug test result" : "the alcohol test result");
                    recognized = true;
                } else if (outcome.matches(".*\\bpositive\\b.*") && (drug || !MEASUREMENT.matcher(text).find())) {
                    facts.add(drug ? POSITIVE_DRUG_SCREEN : BAC_UNKNOWN);
                    recognized = true;
                }
            }
            // Run every extractor, even after a match. Recognition belongs to a statement,
            // while citations and disclosure checks belong to the original physical lines.
            boolean screeningResult = recognized;
            boolean incomplete = false;
            boolean pendingInsurance = false;
            for (String statement : FIELD.matcher(text).replaceFirst("").split("(?<=[.!?;]) +")) {
                boolean understood = screeningResult;
                screeningResult = false;
                understood |= delivery.observe(statement, p);
                understood |= identification.observe(statement, facts);
                // Keep validity qualifiers together even when the speaker changes mid-sentence.
                var insurance = OTHER_INSURANCE.matcher(statement);
                if (insurance.find()) {
                    facts.add(THIRD_PARTY);
                    insuranceAtIncident(statement.substring(insurance.start()));
                    understood = true;
                }
                for (String clause : statement.split("(?:, | (?:and|but|while|when|whereas) )"
                        + "(?=(?:i |my bac|(?:the )?(?:policyholder|driver|" + OTHER + "|passenger|another driver) ))")) {
                    String direct = ExclusionSignal.directAccount(clause, p, signals);
                    understood |= !direct.equals(clause);
                    if (!direct.isBlank()) understood |= sentence(direct, summary, lines, p);
                }
                if (NarrativeContext.pendingInsurance(statement)) {
                    facts.add(INSURANCE_PENDING);
                    pendingInsurance = true;
                    understood = true;
                }
                if (!understood && !NarrativeContext.incidental(statement, facts)) incomplete = true;
                recognized |= understood;
            }
            if (recognized) {
                if (incomplete) lines.issues.add("unsupported CLAIM line " + (p.start() + 1));
                // Keep contact and certificate details local, including any text sharing their line.
                String field = pendingInsurance ? "third-party insurance" : "incident facts";
                if (readings.size() == before + 1) {
                    field = switch (readings.getLast().subject()) {
                        case THIRD_PARTY -> "third-party BAC";
                        case POLICYHOLDER -> "policyholder BAC";
                        case DRIVER -> "driver BAC";
                        case SUMMARY -> "BAC summary";
                        case UNSPECIFIED -> "unattributed BAC";
                    };
                }
                lines.cite(p, field);
                return;
            }
            if (text.matches("(?:location|weather|road conditions): .+|"
                    + "(?:police report|witnesses): (?:none|no|unknown|not filed|n/a)")) return;
        }
        lines.unsupported(p);
    }

    private boolean sentence(String s, boolean summary, Lines lines, Passage source) {
        boolean recognized = false;
        if (s.matches(".*\\b(?:(?:i|policyholder|insured|driver) (?:was|am|is) (?:in )?(?:a |the )?passenger(?: seat)?|"
                + "not (?:the )?driver|not driving(?! under the influence of )|did not drive|"
                + "(?:another person|someone else|partner|friend|colleague|spouse) was driving)\\b.*")) {
            facts.add(NON_DRIVER);
            recognized = true;
        }
        if (s.matches("it was (?:raining|snowing|foggy|dark|dry)[.;]?")) return true;
        boolean firstPerson = s.matches(".*\\bi (?:was driving|drove|collided|struck|hit)\\b.*");
        if (firstPerson || s.matches(".*\\bpolicyholder was driving\\b.*")) {
            if (driver == Driver.THIRD_PARTY) lines.issues.add("conflicting driver identity");
            if (firstPerson) facts.add(FIRST_PERSON_DRIVER);
            driver = Driver.POLICYHOLDER;
            recognized = true;
        }
        if (s.matches(".*\\b(?:no collision|did not (?:hit|collide|strike)|no damage|undamaged|not damaged)\\b.*")) {
            lines.issues.add("verify the reported collision and vehicle damage");
            return true;
        }
        if (s.matches(".*\\b(?:collision|collided with|crashed into|was hit by|struck (?:a|the)|"
                + "hit (?:a|the) (?:barrier|wall|tree|pole|(?:concrete |metal |wooden )?bollard)|"
                + "rear[- ]ended|hit from behind|struck from behind)\\b.*")) {
            type = IncidentType.COLLISION;
            recognized = true;
        }
        if (s.matches(".*\\b(?:" + OWN + " (?:was |is |has |sustained |suffered |had )?(?:\\w+ ){0,3}damage[d]?"
                + "|damage to " + OWN + "|my (?:front|rear) bumper (?:was )?damaged)\\b.*")) {
            damage = DamagedProperty.INSURED_VEHICLE;
            recognized = true;
        }
        if (s.matches(".*\\b(?:claim|claiming|claimed|request|requesting|seeking)\\b.*"
                + "\\b(?:belongings|personal effects|liability|injury|injuries|rental|contents|luggage)\\b.*")) {
            lines.issues.add("verify the additional loss requested");
            recognized = true;
        }

        if (s.matches(".*\\b(?:i am|i'm) (?:only claiming for (?:the|my) (?:car|vehicle)"
                + "|claiming for (?:those|them) as well as (?:for )?(?:the|my) (?:car|vehicle))[.;]?")) {
            if (s.contains("only claiming")) vehicleOnly = true;
            else claimsBoth = true;
            recognized = true;
        }
        recognized |= fault(s);
        boolean otherActor = s.matches("^(?:(?:at|during) (?:the )?(?:impact|collision|accident),? )?"
                + "(?:the )?(?:" + OTHER + "|passenger|another driver)\\b.*");
        int priorSignals = signals.size();
        if (otherActor || ConductEvidence.otherMotoristActed(s)) {
            recognized = true;
        } else {
            boolean deliberate = INTENTIONAL_DAMAGE.matcher(s).find()
                    || s.matches("i reversed into (?:a|the|his|her|their|another) "
                            + "(?:car|van|truck|vehicle|motorcycle|bus) on purpose[.;]?");
            var ride = FORMER_USE.matcher(s).find() && USE_SUBJECT.matcher(s).find()
                    ? ExclusionSignal.Ride.HISTORICAL : ExclusionSignal.ride(s);
            boolean eventRecognized = ConductEvidence.backgroundEvent(s) || event(s);
            signals.addAll(ExclusionSignal.unresolved(s, source, deliberate, eventRecognized, ride));
            recognized |= ConductEvidence.collisionAccount(s);
            recognized |= eventRecognized || ride != ExclusionSignal.Ride.NONE || signals.size() > priorSignals;
            recognized |= use(s, deliberate, ride);
        }
        if (!otherActor && s.matches(".*\\bblood sample\\b.{0,100}\\b(?:test |lab )?result (?:was |of )?"
                + DECIMAL + " *‰.*")) {
            // A result without explicit analyte and driver attribution is a question, never a BAC fact.
            signals.add(new ExclusionSignal(Rule.IMPAIRMENT, source, "verify what was measured and whose sample it was"));
            recognized = true;
        }
        boolean impairmentRecognized = impairment(s, summary, lines);
        if (!otherActor && !impairmentRecognized && ExclusionSignal.possibleDrugImpairment(s)) {
            signals.add(new ExclusionSignal(Rule.DRUGS, source, "verify possible impairment of the driver"));
            recognized = true;
        }
        recognized |= impairmentRecognized;
        if (signals.size() == priorSignals && !OTHER_INSURANCE.matcher(s).find()
                && s.matches(".*\\b(?:allegedly|possibly|suspected|disputed|uncertain|may have|might have)\\b.*")) {
            lines.issues.add("verify tentative incident evidence");
        }
        return recognized;
    }

    private boolean fault(String s) {
        boolean matched = false;
        if (s.matches(".*\\b(?:no (?:other vehicles?|third[- ]party) (?:(?:was|were) )?involved|single[- ]vehicle (?:collision|accident))\\b.*")
                || s.matches("no other (?:person or vehicle|vehicle or person) was involved[.;]?")) {
            facts.add(NO_THIRD_PARTY);
            if (s.contains("other vehicle") || s.matches(".*single[- ]vehicle.*")) facts.add(SINGLE_VEHICLE);
            matched = true;
        }
        if (s.matches(".*\\b(?:i|we|" + OWN + ") (?:was |were |had been |had come to a )?"
                + "(?:stationary|stopped|standstill|at a standstill|waiting at a red light)\\b.*")) {
            facts.add(STATIONARY);
            matched = true;
        }
        if (s.matches(".*\\b(?:i|" + OWN + ") was (?:moving|not stationary)\\b.*")) {
            facts.add(MOVING);
            matched = true;
        }
        if (s.matches(".*\\b(?:was |were |got |been )(?:rear[- ]ended|(?:hit|struck) from behind)\\b.*"
                + "|.*\\b(?:hit|struck|crashed into|collided with) (?:the )?(?:rear|back) of (?:the )?" + OWN + "\\b.*"
                + "|.*\\b(?:another (?:car|vehicle)|" + OTHER + ") rear[- ]ended (?:me|" + OWN + ")\\b.*")) {
            facts.add(REAR_ENDED);
            facts.add(THIRD_PARTY);
            matched = true;
        }
        if (s.matches(".*\\b" + OTHER + " (?:has )?(?:admitted|accepted|acknowledged) (?:full )?"
                + "(?:fault|liability|responsibility)\\b.*")) {
            facts.add(ADMISSION);
            facts.add(THIRD_PARTY);
            matched = true;
        }
        if (s.matches(".*\\b(?:i|policyholder|insured) (?:was |is )?(?:not at fault|blameless|without fault)\\b.*")
                || s.matches("i was (?:stationary (?:with the handbrake on )?and was )?not to blame[.;]?")) {
            facts.add(NO_FAULT);
            matched = true;
        }
        if (s.matches(".*\\b(?:i|policyholder|insured) (?:was at fault|is at fault|admitted fault|"
                + "accepted liability|caused the accident)\\b.*")) {
            facts.add(AT_FAULT);
            matched = true;
        }
        if (s.matches(".*\\b" + OTHER + " (?:was |is |has been )?(?:identified|insured|uninsured|unidentified|"
                + "not (?:insured|identified)|had valid insurance|provided (?:proof of insurance|insurance details))\\b.*")) {
            facts.add(THIRD_PARTY);
            if (s.matches(".*\\b(?:not identified|unidentified)\\b.*")) facts.add(UNIDENTIFIED);
            else if (s.matches(".*\\b(?:identified|provided insurance details)\\b.*")) facts.add(IDENTIFIED);
            matched = true;
        }
        return matched;
    }

    private void insuranceAtIncident(String detail) {
        if (detail.matches(".*\\b(?:unknown|pending|possibly|unconfirmed|unclear|uncertain|unverified|maybe|"
                + "do not know|don't know|unsure|cannot confirm|whether|may have|might have|disputed|"
                + "not (?:been )?(?:verified|confirmed))\\b.*")) return;

        detail = detail.replaceAll("\\b(?:wasn't|weren't|isn't|aren't)\\b", "not");
        // An inactive policy challenges a waiver without ruling out other insurance.
        boolean replacement = ACTIVE_REPLACEMENT.matcher(detail).find();
        if (!replacement && INACTIVE_AT_INCIDENT.matcher(detail).find()) facts.add(INACTIVE_POLICY_AT_INCIDENT);
        boolean endedBefore = detail.matches(".*\\b(?:expired|lapsed|ended|cancelled) (?:before|prior to) "
                + INCIDENT + "\\b.*");
        boolean absent = detail.matches(".*\\b(?:uninsured|not insured|no (?:valid |active |current )?insurance)\\b.*")
                || endedBefore && detail.matches(".*\\bno (?:other|replacement) (?:insurance|cover(?:age)?|policy)\\b.*");
        boolean active = replacement
                || detail.matches(".*\\b(?<!not )(?:active|valid|in force|insured)" + AT_INCIDENT + ".*");
        if (absent) facts.add(UNINSURED);
        if (active) facts.add(INSURED);
        if (absent || active) return;

        // A past policy is neither proof of current insurance nor evidence against a replacement.
        boolean endedLater = detail.matches(".*\\b(?:expired|lapsed|ended) after " + INCIDENT + "\\b.*");
        if (!endedLater && detail.matches(".*\\b(?:previously|formerly|expired|lapsed|ended|cancelled|inactive|"
                + "no longer|used to be|but|only|subject to|not)\\b.*")) return;
        // Do not absorb trailing qualifications into an insurer's name.
        if (endedLater || detail.matches(".*\\b(?:insured|valid insurance|proof of insurance)"
                + "(?: (?:by|with) [\\p{L}\\d &.'-]+(?: \\([^()]+\\))?)?(?: and identified)?")) {
            facts.add(INSURED);
        }
    }

    private boolean event(String s) {
        boolean track = s.matches(".*\\b(?:track[- ]day|track session|circuit session)\\b.*");
        boolean circuit = s.matches(".*\\b(?:race ?track|circuit|closed track|raceway)\\b.*");
        if (s.matches(".*\\bclosed (?:track|circuit)\\b.*")) facts.add(CLOSED_CIRCUIT);
        // Remove only the described activity. A spectator says nothing about the driver's own event.
        var observed = OBSERVED_EVENT.matcher(s);
        boolean spectator = observed.find();
        String own = spectator ? observed.replaceAll(" ") : s;
        if (own.matches(".*\\b(?:as a spectator|as a marshal|as an official)\\b.*")) {
            own = own.replaceFirst("\\bdriving in " + CONTEST + "\\b", " ");
            spectator = true;
        }
        var denied = DENIED_EVENT.matcher(own);
        boolean noncompetitive = denied.find();
        String remaining = noncompetitive ? denied.replaceAll(" ") : own;
        boolean competitive = PARTICIPATION.matcher(remaining).find()
                || COLLISION_DURING_EVENT.matcher(remaining).find();
        boolean unclear = !competitive && EVENT_REFERENCE.matcher(remaining).find();
        boolean untimed = s.matches(".*\\b(?:untimed|not timed|no (?:lap )?(?:timing|times)|without timing)\\b.*");
        if (track) facts.add(TRACK);
        if (circuit) facts.add(CIRCUIT);
        if (noncompetitive) facts.add(NONCOMPETITIVE);
        if (untimed) facts.add(UNTIMED);
        if (competitive) facts.add(COMPETITIVE);
        if (unclear) facts.add(PARTICIPATION_UNCLEAR);
        return track || circuit || spectator || noncompetitive || untimed || competitive || unclear;
    }

    private boolean use(String s, boolean deliberate, ExclusionSignal.Ride ride) {
        boolean matched = false;
        if (deliberate) {
            facts.add(INTENTIONAL);
            matched = true;
        }
        if (s.matches(".*\\b(?:accidental|accidentally|not intentional|did not intentionally|unintentional)\\b.*")) {
            facts.add(ACCIDENTAL);
            matched = true;
        }
        // A past job or permission alone says nothing about the trip under review.
        if (ride == ExclusionSignal.Ride.HISTORICAL) {
            if (s.matches(".*\\b(?:still|since|now|today|currently|continued|started|began|"
                    + "at (?:the )?(?:impact|collision|incident|accident|time)|this trip|during|"
                    + "and|but|while|until|which|bought|purchased|renewed)\\b.*")) {
                facts.add(COMMERCIAL_TIMING_UNCLEAR);
            }
            return true;
        }
        if (ride == ExclusionSignal.Ride.PAID) {
            facts.add(PAID_USE);
            facts.add(COMMERCIAL);
            matched = true;
        }
        var deniedService = DENIED_SERVICE.matcher(s);
        if (deniedService.find()) {
            s = deniedService.replaceAll(" ");
            matched = true;
        }
        // A denial of a specific job says nothing about other commercial activities.
        var deliveries = DELIVERY.matcher(s);
        boolean deliveryMentioned = false;
        while (deliveries.find()) {
            deliveryMentioned = true;
            if (deliveries.group(1) != null || DELIVERY_DENIAL.matcher(s.substring(0, deliveries.start())).find()) {
                facts.add(NO_PAID_DELIVERY);
            } else {
                facts.add(PAID_DELIVERY);
                facts.add(PAID_USE);
                facts.add(COMMERCIAL);
            }
        }
        if (!deliveryMentioned && DELIVERY_QUESTION.matcher(s).find()) {
            facts.add(DELIVERY_PAYMENT_UNCLEAR);
            deliveryMentioned = true;
        }
        matched |= deliveryMentioned;
        if (s.matches(".*\\b(?:no commercial use|not (?:being )?used (?:for commercial purposes|commercially)"
                + "|(?:did not use|didn't use|not using|wasn't using) (?:the |my )?(?:vehicle|car) for commercial purposes"
                + "|(?:private|personal) (?:use|purposes)|not (?:for )?commercial|non[- ]commercial)\\b.*")) {
            facts.add(PRIVATE);
            matched = true;
        } else if (s.matches(".*\\b(?:commercial use|commercial purposes|"
                + "used commercially|taxi service|for hire|hire or reward)\\b.*")) {
            facts.add(COMMERCIAL);
            if (s.matches(".*\\b(?:paying passengers|taxi service|for hire|hire or reward)\\b.*")) {
                facts.add(PAID_USE);
            }
            matched = true;
        }
        if (s.matches(".*\\b(?:(?:without|no|did not have|did not obtain) (?:a |any )?(?:prior )?written endorsement"
                + "|written endorsement (?:was )?(?:absent|denied|not (?:granted|obtained)))\\b.*")) {
            facts.add(NO_ENDORSEMENT);
            matched = true;
        } else if (s.matches(".*\\b(?:(?:with|had|held|obtained|granted) (?:a )?prior written endorsement"
                + "|prior written endorsement (?:was )?(?:in place|granted|obtained|confirmed))\\b.*")) {
            facts.add(ENDORSED);
            matched = true;
        } else if (s.contains("written endorsement")) {
            // A request alone is neither a grant nor a refusal.
            matched = true;
        }
        return matched;
    }

    private Subject subject(String prefix, boolean summary) {
        if (prefix.matches(".*\\b(?:" + OTHER + "|another driver)\\b.*")) return Subject.THIRD_PARTY;
        if (prefix.matches(".*\\b(?:passenger|witness|unknown|unidentified)\\b.*")) return Subject.UNSPECIFIED;
        if (prefix.matches(".*\\b(?:my|policyholder|i)\\b.*")) return Subject.POLICYHOLDER;
        if (prefix.matches(".*\\bdriver\\b.*")) return Subject.DRIVER;
        if (summary && !prefix.matches(".*\\b(?:person|somebody|someone|rider)\\b.*")) return Subject.SUMMARY;
        return Subject.UNSPECIFIED;
    }

    private boolean impairment(String s, boolean summary, Lines lines) {
        boolean matched = false;
        var values = MEASUREMENT.matcher(s);
        int start = 0;
        while (values.find()) {
            String prefix = s.substring(start, values.start());
            Subject who = subject(prefix, summary);
            String suffix = s.substring(values.end()).stripLeading();
            if (suffix.matches("(?:of|for|in|by|on|from) (?:the )?(?:policyholder|driver|" + OTHER
                    + "|another driver|passenger|witness)\\b.*")) {
                Subject after = subject(suffix.split("[,;]|\\band\\b", 2)[0], false);
                who = who == Subject.UNSPECIFIED || who == Subject.SUMMARY || who == after
                        ? after : Subject.UNSPECIFIED;
            }
            if (who == Subject.POLICYHOLDER && s.matches(".*\\b(?:breath(?:alyser|alyzer)?|test|tested|measured)\\b.*")) {
                facts.add(TESTED_HOLDER);
            }
            if (s.matches(".*\\b(?:subject|person|driver) (?:is |was )?unknown\\b.*")) who = Subject.UNSPECIFIED;
            String unit = values.group(2) == null ? "" : values.group(2).replaceAll("p(?:er mille|romille)", "‰");
            if (suffix.matches("(?:[a-z]+/\\w+|ppm|percent|mg|g)\\b.*")
                    || prefix.matches(".*\\b(?:not|no|denied|negative|unconfirmed)\\b.*")) {
                facts.add(BAC_UNKNOWN);
            }
            var time = TIME.matcher(s);
            String observedAt = time.find() ? time.group() : "";
            if (time.find() || s.matches(".*\\b(?:yesterday|previously|earlier|later|last night)\\b.*")) {
                facts.add(BAC_UNKNOWN);
            }
            readings.add(new Reading(who, new BigDecimal(values.group(1).replace(',', '.')), unit, observedAt));
            start = values.end();
            matched = true;
        }
        if (s.matches(".*\\b(?:bac|blood alcohol (?:content|level|concentration))\\b.*") && !matched) {
            facts.add(BAC_UNKNOWN);
            matched = true;
        }
        if (s.matches(".*\\b(?:" + OTHER + "|another driver)\\b.*")) return matched;
        // A passenger can be the object of transport, or the subject of the impairment report.
        // Consume an object only when the qualifier clearly refers back to the driver.
        s = s.replaceFirst("\\b(driving|transporting|carrying) (?:a |the |my )?passengers? while ", "$1 while ");
        if (s.matches(".*\\bpassengers?\\b.*")) return matched;
        // Remove only the qualified phrase so independent or contradictory evidence remains visible.
        var qualified = QUALIFIED_IMPAIRMENT.matcher(s);
        while (qualified.find()) {
            matched = true;
            if (qualified.group("reported") != null) {
                lines.issues.add("the reported impairment statement");
            } else {
                facts.add(qualified.group("drug") != null ? NO_DRUGS : NO_ALCOHOL);
            }
        }
        s = qualified.replaceAll(" ");
        if (s.matches(".*\\b(?:no (?:evidence of )?alcohol|negative for alcohol|"
                + "alcohol (?:test )?(?:was )?negative|sober|did not consume alcohol)\\b.*")) {
            facts.add(NO_ALCOHOL);
            matched = true;
        } else if (s.matches(".*\\b(?:under the influence of alcohol|intoxicated|had been drinking|was drinking|"
                + "over the alcohol limit|drunk)\\b.*")) {
            facts.add(IMPAIRED);
            matched = true;
        }
        if (s.matches(".*\\b(?:no (?:alcohol or )?(?:drugs|controlled substances)|negative for (?:alcohol and )?drugs|"
                + "drug test (?:was )?negative)\\b.*")) {
            facts.add(NO_DRUGS);
            matched = true;
        } else if (s.matches(".*\\b" + DRUG_EFFECT + "\\b.*")) {
            facts.add(DRUGS);
            matched = true;
        }
        return matched;
    }
}
