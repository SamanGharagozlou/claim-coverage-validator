package io.github.samangharagozlou.claimcoverage;

import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.pattern;

/** A refusal at the scene is not a final identification result. */
final class DriverIdentification {
    private static final String DRIVER = "the (?:other )?(?:driver|motorist)";
    private static final String SUBJECT = "(" + DRIVER + "|him|her)";
    private static final Pattern REFUSAL = pattern("^" + DRIVER
            + "(?: (?:apologised|apologized|stopped),? (?:then|but))? refused to give (?:his|her|their) name\\b");
    private static final String POLICE = "^(?:(?:\\d+|one|two|three|four|five|several) days? later,? )?"
            + "(?:the )?police ";
    private static final Pattern FOUND = pattern(POLICE + "(?:traced|identified) " + SUBJECT
            + "(?: from (?:the )?(?:number |licen[cs]e )?plate)?(?: and (?:he|she) gave them (?:his|her) details)?[.;]?$");
    private static final Pattern NOT_FOUND = pattern(POLICE + "(?:never (?:traced|identified)|"
            + "closed (?:the )?(?:file|investigation|case)[^.;]{0,40} without (?:ever )?(?:tracing|identifying)) "
            + SUBJECT + "(?:,? so i have no (?:name|address|details)\\b[^.;]{0,65})?[.;]?$");
    private static final Pattern CONFIRMATION = pattern("^(?:his|her|the other driver's) insurer"
            + "(?:, [\\p{L} '-]{1,50},)? (?:confirmed(?: that)?|emailed me to say) "
            + "(?:his|her|the) policy was (?:in force|valid|active) "
            + "(?:at (?:the )?impact|on the day of the (?:accident|collision|incident))[.;]?$");

    // A short statement about the narrator alone does not introduce another possible driver.
    private boolean driverContext;

    boolean observe(String statement, Set<Fact> facts) {
        if (statement.matches("i was (?:stationary|not at fault|not to blame)[.;]?")) return false;
        boolean previousDriver = driverContext;
        driverContext = false;
        if (REFUSAL.matcher(statement).find()
                || statement.matches(DRIVER + " (?:drove away|drove off|left the scene)[.;]?")) {
            driverContext = true;
            facts.add(THIRD_PARTY);
            return true;
        }
        var search = FOUND.matcher(statement);
        boolean found = search.matches();
        if (!found) search = NOT_FOUND.matcher(statement);
        if ((found || search.matches()) && (previousDriver || search.group(1).startsWith("the "))) {
            facts.add(THIRD_PARTY);
            facts.add(found ? IDENTIFIED : UNIDENTIFIED);
            driverContext = found;
            return true;
        }
        if (previousDriver && facts.contains(IDENTIFIED) && CONFIRMATION.matcher(statement).matches()) {
            facts.add(INSURED);
            return true;
        }
        return false;
    }
}
