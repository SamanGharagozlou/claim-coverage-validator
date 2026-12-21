package io.github.samangharagozlou.claimcoverage;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.CoverageRules.Rule;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.Passage;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.pattern;

/** A question about a specific passage. Only an applicable policy term can turn it into a referral. */
record ExclusionSignal(Rule rule, Passage source, String question) {
    enum Ride { NONE, CLEARED, HISTORICAL, PAID, QUESTION }

    private static final String TRANSPORT = "(?:driv(?:e|ing)|drove|carry(?:ing)?|carried|transport(?:ed|ing)?|"
            + "ferry(?:ing)?|ferried)";
    private static final String RIDERS = "(?:passengers?|customers?|riders?|clients?|commuters?)";
    private static final Pattern PAID_RIDE = pattern("\\b(?:i|(?:the )?(?:driver|policyholder)) (?:was |am )?"
            + TRANSPORT + " (?:for a fare|(?:(?:a|the|some|two|three) )?(?:(?:fare[- ])?paying " + RIDERS
            + "|" + RIDERS + " (?:for (?:money|cash|pay|payment|a fee|a fare|compensation)"
            + "|who paid me for (?:the |this )?(?:trip|ride|journey))))\\b");

    private static final Pattern REPORT = pattern("\\b(?:said|says|alleged|alleges|claimed|claims|reported|"
            + "accused me of|according to (?:a |the )?(?:witness|other driver))\\b[,: ]+(?:that )?");
    private static final Pattern OTHER_SUBJECT = pattern("^(?:the )?(?:other (?:driver|motorist|party)|"
            + "third[- ]party|another driver|passenger|my passenger)\\b");
    private static final Pattern INTENT = pattern("\\b(?:deliberate(?:ly)?|intentional(?:ly)?|on purpose|"
            + "purposely|wilful(?:ly)?)\\b");
    private static final Pattern RACE = pattern("\\b(?:racing|race|competitor|competition|competitive|"
            + "time trial|speed trial|rally)\\b");
    private static final Pattern DRUG = pattern("\\b(?:controlled substances?|drugs?|narcotics?|cannabis)\\b");
    private static final Pattern ALCOHOL = pattern("\\b(?:drunk|intoxicated|alcohol|bac)\\b");
    private static final Pattern WORK = pattern("\\b(?:commercial|hire|taxi|paid|paying|fare|for money|"
            + "for cash|for payment|for a fee|courier)\\b");
    private static final Pattern COST_SHARING = pattern("\\b(?:shar\\w*|split\\w*|contribut\\w*)\\b.{0,30}"
            + "\\b(?:petrol|gas|fuel|expenses|travel costs)\\b");
    private static final Pattern RIDE = pattern("\\b" + TRANSPORT
            + " (?:(?:a|the|my|some|two|three|fare-paying|paying) ){0,3}" + RIDERS + "\\b");
    private static final Pattern PAYMENT = pattern("\\b(?:fare|paid me|compensation|earnings|income|tips?|"
            + "cash|money|paying|payment|fee|reward|pay|gratuity|price)\\b");
    private static final Pattern RECEIPT = pattern("\\b(?:passenger|rider|customer|client) "
            + "(?:gave|paid|handed) me (?:cash|money|a fee|a tip)\\b");

    static boolean possibleDrugImpairment(String text) {
        return DRUG.matcher(text).find()
                && text.matches(".*\\b(?:impair\\w*|influence|effects?|intoxicat\\w*)\\b.*")
                && !text.matches(".*\\b(?:passengers?|other driver|another driver|third party|not|never|no)\\b.*");
    }

    static Ride ride(String text) {
        if (PAID_RIDE.matcher(text).find()) return Ride.PAID;
        if (COST_SHARING.matcher(text).find() || RECEIPT.matcher(text).find()
                || text.matches(".*\\b" + TRANSPORT + " in exchange for (?:a )?(?:fare|payment|money)\\b.*")) {
            return Ride.QUESTION;
        }
        var ride = RIDE.matcher(text);
        if (!ride.find()) return Ride.NONE;
        String before = text.substring(0, ride.start());
        String after = text.substring(ride.end()).stripLeading();
        if (before.matches(".*\\b(?:not|never|wasn't|didn't|used to) ")
                || after.matches("(?:with no (?:payment|compensation)|without (?:compensation|payment|pay)|"
                    + "free of charge|for free|who (?:handed|gave) (?:cash|money) to (?!me\\b).+)\\b.*")) {
            return Ride.CLEARED;
        }
        return PAYMENT.matcher(text).find() ? Ride.QUESTION : Ride.NONE;
    }

    String reason() {
        int first = source.start() + 1;
        int last = source.end() + 1;
        return question + " (claim " + (first == last ? "line " + first : "lines " + first + "–" + last) + ")";
    }

    // Isolate the attributed words before ordinary fact extraction. A speaker is not the subject.
    static String directAccount(String text, Passage source, List<ExclusionSignal> signals) {
        var report = REPORT.matcher(text);
        if (!report.find()) return text;
        String subject = text.substring(report.end());
        if (OTHER_SUBJECT.matcher(subject).find()) return text.substring(0, report.start());
        int before = signals.size();
        if (INTENT.matcher(subject).find() || ConductEvidence.purposeToDamage(subject)) signals.add(new ExclusionSignal(Rule.INTENT, source,
                "verify the allegation of deliberate damage"));
        if (RACE.matcher(subject).find() || ConductEvidence.competition(subject)) signals.add(new ExclusionSignal(Rule.COMPETITION, source,
                "verify the reported participation"));
        if (DRUG.matcher(subject).find()) signals.add(new ExclusionSignal(Rule.DRUGS, source,
                "verify the reported driver impairment"));
        if (ALCOHOL.matcher(subject).find()) signals.add(new ExclusionSignal(Rule.IMPAIRMENT, source,
                "verify the reported alcohol involvement"));
        if (WORK.matcher(subject).find()) signals.add(new ExclusionSignal(Rule.COMMERCIAL, source,
                "verify the reported paid activity"));
        return signals.size() == before ? text : text.substring(0, report.start());
    }

    // Scope these checks to the current clause. A fact elsewhere cannot explain this passage.
    static List<ExclusionSignal> unresolved(String text, Passage source, boolean deliberate,
                                            boolean eventRecognized, Ride ride) {
        var result = new ArrayList<ExclusionSignal>();
        if (!deliberate && (INTENT.matcher(text).find() || ConductEvidence.purposeToDamage(text))
                && !text.matches(".*\\b(?:not|never|wasn't|didn't) "
                + "(?:\\w+ ){0,5}(?:intentional(?:ly)?|deliberate(?:ly)?|on purpose)\\b.*")) {
            result.add(new ExclusionSignal(Rule.INTENT, source, "verify whether the damage was deliberate"));
        }
        if (!eventRecognized && (ConductEvidence.competition(text)
                || text.matches(".*\\b(?:competitor|time trial|motor race|rally)\\b.*"))
                && !text.matches(".*\\b(?:near|watched|watching|spectator|not|never|wasn't|didn't)\\b.*")) {
            result.add(new ExclusionSignal(Rule.COMPETITION, source, "verify the driver's participation"));
        }
        if (ride == Ride.QUESTION) {
            result.add(new ExclusionSignal(Rule.COMMERCIAL, source, "verify whether transport was for payment"));
        }
        return result;
    }
}
