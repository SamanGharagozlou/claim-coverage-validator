package io.github.samangharagozlou.claimcoverage;

import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.DocumentParser.pattern;

/** English cues shared by the parser and the optional second reading. No cue here applies an exclusion. */
final class ConductEvidence {
    private static final Pattern HISTORICAL = pattern("\\b(?:formerly|previously|used to|last (?:week|month|year)|"
            + "yesterday|(?:days?|weeks?|months?|years?) back|ago)\\b");
    private static final Pattern BEFORE = pattern("\\bbefore (?:the )?(?:impact|incident|accident|collision)\\b");
    private static final Pattern CURRENT = pattern("\\b(?:today|now|again|currently|still|this time|"
            + "at (?:the )?(?:impact|incident|accident|collision))\\b");
    private static final Pattern MOTORIST = pattern("\\b(?:when|while|as|then|and|but) "
            + "(?:a|an|the|another) (?:[a-z]+ ){0,2}(?:driver|motorist) "
            + "(?:(?:deliberately|intentionally|purposely) )?"
            + "(?:hit|struck|pulled|turned|swerved|drove|rammed|crashed|smashed|steered|reversed|accelerated)\\b");
    private static final Pattern CHANGED_SUBJECT = pattern("\\b(?:i|we|the policyholder|insured driver)\\b");
    private static final Pattern CONTEST = pattern("\\b(?:timed (?:runs?|laps?|stages?)|hill[- ]climbs?|"
            + "rally stage|rac(?:ing|ed) (?:to|for|against)|compet(?:ing|ed) (?:in|at|against)|"
            + "(?:bet|wagered|challenged)\\b.{0,95}\\b(?:first|faster|win|beat))\\b");
    // A lap target or a contest to finish first can justify a question. A venue or the word
    // "contest" alone says nothing about the driver's objective.
    private static final Pattern TIMING_GOAL = pattern("\\b(?:(?:beat|better|improve|break) "
            + "(?:[\\p{L}'-]+ ){0,3}lap (?:time|record)|(?:set|post|record) (?:the |a )?fastest lap)\\b");
    private static final Pattern DRIVING_CONTEST = pattern("\\b(?:driving in|entered|joined|competing in|took part in) "
            + "(?:a |the )?(?:(?:speed|driving|motoring) contest|contest (?:to |for )"
            + "[^.;!?]{0,80}\\b(?:first|fastest|faster|quickest|shortest time))\\b");
    private static final Pattern OBSERVER = pattern("\\b(?:watch(?:ed|ing)?|spectator|grandstand|onlooker)\\b");
    private static final Pattern EVENT = pattern("\\b(?:race[ds]?|racing|compet(?:e[ds]?|ing|ition)|rall(?:y|ies)|"
            + "sprint|outpace|hill[- ]climbs?|timed (?:laps?|runs?)|finish line|against the clock)\\b");
    private static final Pattern PARTICIPANT = pattern("\\b(?:entered|took part|participated|joined|competed|competing|"
            + "raced|was racing|were racing|overtook|went on to|then i|then we)\\b");
    private static final Pattern PURPOSE = pattern("\\b(?:(?:meant|wanted|planned|intended|decided|set out|tried) to "
            + "(?:deliberately )?(?:wreck|ruin|destroy|smash|write off|damage|dent|crush|ram)|"
            + "wanted (?:my|the|it|our) (?:[a-z]+ ){0,6}(?:wrecked|destroyed|ruined|damaged|smashed|written off)|"
            + "(?:aim|plan|intention|goal) was to (?:wreck|damage|destroy|write off|smash|"
            + "put (?:my|the|our) (?:car|van|vehicle) out of action))\\b");
    // Require a direct vehicle-part object for ambiguous verbs such as "break".
    private static final Pattern PART_DAMAGE = pattern("\\b(?:(?:meant|wanted|planned|intended|decided|set out|tried) to "
            + "|(?:aim|plan|intention|goal) was to )(?:deliberately )?(?:break|shatter|crack|split) (?:my|our|the|a|an|its) "
            + "(?:(?:own|left|right|rear|front|side|wing|driver's|passenger) ){0,3}"
            + "(?:windscreens?|windshields?|windows?|mirrors?|headlights?|headlamps?|tail lights?|"
            + "bumpers?|doors?|bonnets?|axles?|wheels?|grilles?|taillights?)\\b");
    private static final Pattern MANEUVER = pattern("\\b(?:meant|planned|intended|wanted) to "
            + "(?:park|turn|reach|leave|reverse|nose|pull|avoid|stop|brake|prevent)\\b");
    private static final Pattern ACCIDENT = pattern("\\b(?:misjudged|lost control|skidded|slid|braked|ran wide|"
            + "steered (?:hard )?away|brakes? failed)\\b");
    private static final Pattern IMPACT = pattern("\\b(?:hit|struck|scraped|collided|clipped|ploughed|plowed|"
            + "crunched|crashed|wrecked|bumped|smashed|skidded into|drove into the back)\\b");
    private static final Pattern QUALIFIER = pattern("\\b(?:intentional\\w*|purpose|deliberate\\w*|paid|fee|"
            + "deliveries|delivery|commercial|hire|fare|bac|alcohol|drugs?|insured|insurance|policy|fault|taxi|courier|"
            + "denied|unknown|disputed|suspected|possibly|alleged|witness|might|maybe|if|unless)\\b");

    static boolean past(String s) {
        return HISTORICAL.matcher(s).find() || BEFORE.matcher(s).find();
    }

    // Only switch actors at a new grammatical subject with its own driving verb.
    static boolean otherMotoristActed(String s) {
        var match = MOTORIST.matcher(s);
        if (!match.find() || match.group().contains("insured driver")) return false;
        String before = s.substring(0, match.start());
        return !CHANGED_SUBJECT.matcher(s.substring(match.end())).find()
                && !purposeToDamage(before) && !QUALIFIER.matcher(before).find()
                && !EVENT.matcher(before).find() && !competition(before);
    }

    static boolean competition(String s) {
        return CONTEST.matcher(s).find() || competitiveGoal(s);
    }

    private static boolean competitiveGoal(String s) {
        return TIMING_GOAL.matcher(s).find() || DRIVING_CONTEST.matcher(s).find();
    }

    static boolean purposeToDamage(String s) {
        return PURPOSE.matcher(s).find() || PART_DAMAGE.matcher(s).find();
    }

    static boolean incidentalManeuver(String s) {
        return MANEUVER.matcher(s).find() && !purposeToDamage(s) && ACCIDENT.matcher(s).find()
                && !QUALIFIER.matcher(s).find();
    }

    static boolean backgroundEvent(String s) {
        if (!(EVENT.matcher(s).find() || competitiveGoal(s))
                || QUALIFIER.matcher(s).find() || purposeToDamage(s)) return false;
        if (HISTORICAL.matcher(s).find() && !CURRENT.matcher(s).find()) {
            return !s.matches(".*\\b(?:and|but|then|while|until)\\b.*\\b(?:entered|raced|racing|competed|sprint|rally)\\b.*");
        }
        return OBSERVER.matcher(s).find() && !PARTICIPANT.matcher(s).find()
                && !s.matches(".*\\b(?:then|later|afterwards|now|against the clock|trying to win)\\b.*");
    }

    static boolean collisionAccount(String s) {
        return !QUALIFIER.matcher(s).find() && !EVENT.matcher(s).find() && !competition(s)
                && !purposeToDamage(s) && ACCIDENT.matcher(s).find() && IMPACT.matcher(s).find();
    }
}
