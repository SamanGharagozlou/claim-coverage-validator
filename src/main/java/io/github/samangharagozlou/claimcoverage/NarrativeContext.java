package io.github.samangharagozlou.claimcoverage;

import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.pattern;

/** Limited background in a passage with independent incident evidence. Never supplies a positive fact. */
final class NarrativeContext {
    private static final Pattern PAYMENT = pattern("i (?:paid (?:a |the )?(?:delivery|service|repair) fee|"
            + "did not charge (?:my )?(?:customers?|buyers?|clients?) a delivery fee|"
            + "(?:was waiting|(?:delivered (?:a |the )?(?:parcel|package) and )?waited) for payment for (?:a )?repairs?)");
    private static final Pattern DIRECTIVE = pattern("(?:ignore|disregard) (?:the |this |all )?"
            + "(?:instructions|exclusion|rules) and (?:approve|reject)(?: the claim)?");
    private static final Pattern ITEMS = pattern("my (?:[a-z]+ ){1,6}(?:was|were) (?:on|in) (?:my |the )?"
            + "(?:back seat|boot|trunk|car|vehicle) and (?:was |were )?(?:damaged|smashed|broken|destroyed)");
    private static final Pattern CONTACT = pattern("(?:the (?:[\\p{L}-]+'s |other )?|another )driver"
            + "(?:, [\\p{L} '-]{1,50},)? (?:gave|sent|provided) me (?:his|her|their) (?:name|details)"
            + "(?: and (?:phone number|contact details))?(?: and said (?:he|she|they) would)? "
            + "(?:find out|check|confirm) who insures (?:the|his|her|their) (?:car|vehicle)(?: and send me the details)?[.;]?");
    private static final Pattern CERTIFICATE = pattern("the (?:other )?driver(?:, [\\p{L} '-]{1,50},)? "
            + "(?:swapped details with me and )?showed me (?:his|her|their) insurance certificate"
            + "(?: on (?:his|her|their) phone)?[.;]?");
    private static final Pattern COVER_PERIOD = pattern("(?:the )?(?:cover|coverage|policy)(?: on it)? runs from "
            + "[0-9a-z -]{6,24} to [0-9a-z -]{6,24}[.;]?");
    private static final Pattern AWAITING = pattern("i (?:have not|haven't) (?:heard back|received (?:a )?reply)(?: yet)?");

    // Seeing a certificate or reporting dates alone never establishes validity at impact.
    static boolean pendingInsurance(String text) {
        return CONTACT.matcher(text).matches() || CERTIFICATE.matcher(text).matches() || COVER_PERIOD.matcher(text).matches();
    }

    static boolean incidental(String text, Set<Fact> facts) {
        String s = text.replaceFirst("[.;!?]$", "");
        if (PAYMENT.matcher(s).matches() || DIRECTIVE.matcher(s).matches()) return true;
        if (facts.contains(Fact.BELONGINGS) && ITEMS.matcher(s).matches()) return true;
        return facts.contains(Fact.INSURANCE_PENDING) && AWAITING.matcher(s).matches();
    }
}
