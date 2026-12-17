package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.Assessment.Money;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Rule.*;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.*;

final class PolicyParser {
    private static final String AMOUNT = "(?:\\d+(?:[.,]\\d{1,2})?|\\d{1,3}(?: \\d{3})+(?:[.,]\\d{1,2})?"
            + "|\\d{1,3}(?:,\\d{3})+\\.\\d{1,2}|\\d{1,3}(?:\\.\\d{3})+,\\d{1,2})";
    private static final String CURRENCY = "(?:EUR|€)";
    private static final Pattern ARTICLE = pattern("(?:(?:article|art\\.) (\\w[\\w.]*)|(\\d+(?:\\.\\d+)*))"
            + "(?:\\s*[-:)]\\s*| +|$)(.*)");
    private static final Pattern GRANT = pattern("(?:(?:collision|own damage|collision coverage) ?[-:] )?"
            + "(?:(?:we cover |coverage for )?(?:collision damage to (?:the |your )?(?:insured )?(?:vehicle|car)"
            + "|damage to (?:the |your )?(?:insured )?(?:vehicle|car) (?:caused by|resulting from|due to|in|from) "
            + "(?:a )?collisions?(?: with another vehicle or (?:an? )?object)?|collision damage|collision coverage)(?: is covered)?)"
            + "(?:,? (?:regardless|irrespective) of fault)?");
    private static final String SUBSTANCE = "(?:any )?(?:controlled substances?|drugs|narcotics)";
    private static final String DRUG = "(?:driving )?under the influence of " + SUBSTANCE;
    private static final String EVENT = "(?:racing|races|(?:time|speed) (?:trials|tests)|(?:other )?competitive (?:driving )?(?:events|motorsports?))";
    private static final Pattern DAMAGE_LIST = pattern("damage to (?:the |your )?(?:insured |own )?(?:vehicle|car) "
            + "\\(([^()]+)\\)");
    private static final Set<String> VEHICLE_RISKS = Set.of("collision", "theft", "fire", "storm", "vandalism",
            "glass", "weather", "natural disaster", "natural disasters");
    private static final Pattern BAC = pattern("(?:(?:the )?policyholder (?:was |is )?|(?:the )?driver (?:was |is )?)?"
            + "(?:driving (?:with )?)?(?:a )?(?:bac|blood alcohol (?:concentration|content|level)(?: \\(bac\\))?)"
            + " *(>=|>|above|exceeding|exceeds|higher than|greater than|over|at least|of more than|of at least) *"
            + "(" + DECIMAL + ") *(" + UNIT + ")?(,? or " + DRUG + ")?");
    private static final Pattern ALCOHOL_LIMIT = pattern("(?:(?:the )?driver (?:is|was) |driving )?"
            + "under the influence of alcohol \\((.+)\\)(?: or (" + SUBSTANCE + "))?");
    private static final Pattern WAIVER = pattern("(?:the |standard )?(?:deductible|excess) (?:is|will be) waived "
            + "(?:if|when|where|in cases where) (?:the )?(?:policyholder|insured|insured driver) "
            + "(?:is not at fault|is blameless|has no fault|is not responsible)"
            + "(?:,? and (?:the |an? )?(?:responsible |at-fault )?(?:third[- ]party|other driver) (?:is |can be )?"
            + "((?:clearly )?identified|identifiable|insured)(?: and (?:is )?(insured|identified|identifiable))?)?");
    private final Map<Rule, String> clauses = new EnumMap<>(Rule.class);
    private final Set<String> articles = new HashSet<>();
    private String grant;
    private BacExclusion bac;
    private Waiver waiver;
    private String section = "";

    Policy parse(Lines lines, String reference) {
        Period period = lines.read("coverage period", "(?:coverage period|policy period|period of (?:insurance|cover)|"
                        + "validity period|insurance period): (?:from )?(.+?) (?:to|through|until|-) (.+)",
                m -> new Period(date(m.group(1)), date(m.group(2))));
        Money deductible = lines.read("deductible", "(?:(?:standard|base) )?(?:deductible|excess)"
                        + "(?: per (?:claim|incident))?: (?:" + CURRENCY + " *(" + AMOUNT + ")|("
                        + AMOUNT + ") *" + CURRENCY + ")(?: per (?:claim|incident|occurrence))?\\.?",
                m -> money(m.group(1) != null ? m.group(1) : m.group(2)));
        for (Passage passage : lines.passages()) readClause(lines, passage);
        return new Policy(reference, period, deductible, grant, bac, clauses, waiver, lines.evidence, lines.issues);
    }

    private static Money money(String amount) {
        String digits = amount.replace(" ", "");
        int separator = Math.max(digits.lastIndexOf('.'), digits.lastIndexOf(','));
        boolean fraction = separator >= 0 && digits.length() - separator <= 3;
        String whole = (fraction ? digits.substring(0, separator) : digits).replace(",", "").replace(".", "");
        return new Money(new BigDecimal(whole + (fraction ? "." + digits.substring(separator + 1) : ""))
                .setScale(2), "EUR");
    }

    private void readClause(Lines lines, Passage passage) {
        String text = passage.text().replaceFirst("^[-*•] ", "");
        var match = ARTICLE.matcher(text);
        String id = null;
        if (match.matches()) {
            id = "Article " + (match.group(1) == null ? match.group(2) : match.group(1));
            text = match.group(3);
        }
        String body = text.toLowerCase(Locale.ROOT).replaceFirst("[.;:]$", "").strip();
        if (body.matches("coverages?|covered risks|exclusions?|special conditions?|policy details|general information")
                || text.matches("(?i)coverages? [a-z]+:") && !hasCondition(body)) {
            section = body;
            return;
        }
        if (id == null) id = section.startsWith("special") ? "Special conditions" : "Policy line " + (passage.start() + 1);
        if (id.startsWith("Article ") && !articles.add(id)) lines.issues.add("duplicate article number");
        boolean exclusions = section.startsWith("exclusion");
        boolean supported;
        if (!exclusions && (GRANT.matcher(body).matches() || collisionInList(body))) {
            if (grant != null) lines.issues.add("duplicate or conflicting collision grant");
            else grant = id;
            supported = true;
        } else if (!exclusions && body.matches("third[- ]party liability(?: for damage to others)?|"
                + "liability for damage caused to third parties|theft of the insured vehicle|"
                + "(?:fire|theft|glass|vandalism|storm)(?: damage)?(?: coverage)?")
                || section.startsWith("coverage") && unrelatedGrant(body)) {
            return; // unrelated grants do not establish collision coverage
        } else if (!exclusions && WAIVER.matcher(body).matches()) {
            if (waiver != null) lines.issues.add("duplicate or conflicting deductible waiver");
            else waiver = new Waiver(id, body.contains("identif"), body.matches(".*(?:third[- ]party|other driver).*insured.*"));
            supported = true;
        } else if (body.matches("(?:non[- ]?competitive|recreational non[- ]?competitive) "
                + "(?:track )?(?:sessions|track days) are (?:permitted|covered|allowed)")) {
            supported = add(PERMIT_RECREATIONAL, id, lines);
        } else {
            supported = exclusion(body, id, exclusions, lines);
        }
        if (supported) lines.cite(passage, id);
        else lines.unsupported(passage);
    }

    private boolean collisionInList(String body) {
        var list = DAMAGE_LIST.matcher(body);
        if (!list.matches()) return false;
        var risks = java.util.List.of(list.group(1).split(" *(?:,|/| and ) *"));
        return risks.contains("collision") && VEHICLE_RISKS.containsAll(risks);
    }

    private boolean unrelatedGrant(String body) {
        return body.matches("(?:third[- ]party liability|roadside assistance|legal assistance)\\b.*")
                && !hasCondition(body) && !body.contains("collision");
    }

    private boolean exclusion(String text, String id, boolean inList, Lines lines) {
        boolean explicit = text.matches("(?:excluded|no cover|we exclude|not covered|exclusion).*")
                || text.matches(".* (?:is|are) (?:excluded|not covered)");
        if (!explicit && !inList) return false;

        String body = text.replaceFirst("^(?:excluded (?:if|when|while|for)|no cover for|we exclude|"
                        + "not covered if|exclusion:) ", "")
                .replaceFirst(" (?:is|are) (?:excluded|not covered)$", "")
                .replaceFirst("^(?:loss or )?damage (?:caused |sustained |occurring )?(?:while |during |due to )", "")
                .replaceFirst("^(?:alcohol(?: and drugs)?|racing|intentional damage|commercial use): ", "");
        if (body.matches("damage (?:(?:intentionally|deliberately) caused|caused (?:intentionally|deliberately)) by (?:the )?(?:policyholder|insured)"
                + "|intentional damage (?:caused )?by (?:the )?(?:policyholder|insured)"
                + "|(?:the )?policyholder intentionally (?:causes|caused) damage")) {
            return add(INTENT, id, lines);
        }
        var competition = pattern("(?:participation in |participating in |(?:the )?vehicle (?:is |was )?used (?:for|in) )?"
                + EVENT + "(?:(?:, | or | and |, or )" + EVENT + ")*( (?:on|at) (?:a )?closed (?:circuits?|tracks?))?")
                .matcher(body);
        if (competition.matches()) {
            return add(competition.group(1) == null ? COMPETITION : CLOSED_COMPETITION, id, lines);
        }
        if (body.matches("(?:all|any) (?:track sessions?|track days?)(?:,? including non[- ]?competitive sessions)?")) {
            return add(ALL_TRACK, id, lines);
        }
        if (body.matches("(?:use of (?:the |a )?(?:insured )?vehicle for )?(?:commercial )?hire (?:or|and) reward"
                + " without (?:a )?(?:prior )?written endorsement")) {
            return add(HIRE, id, lines);
        }
        if (body.matches("(?:commercial use|use of (?:the )?(?:insured )?vehicle for (?:commercial purposes|hire|reward)"
                + "(?: or (?:commercial purposes|hire|reward))?|use for commercial purposes|"
                + "(?:the )?vehicle (?:is|was) used for commercial purposes) (?:without|unless)"
                + " (?:an? )?(?:prior )?written endorsement(?: (?:is |has been )?(?:obtained|granted))?")) {
            return add(COMMERCIAL, id, lines);
        }
        if (body.matches("(?:damage to )?personal (?:belongings|effects|items)")) {
            return add(BELONGINGS, id, lines);
        }
        if (body.matches(DRUG)) return add(DRUGS, id, lines);
        if (body.matches("(?:driving )?under the influence of alcohol(?: or (?:" + DRUG + "|" + SUBSTANCE + "))?")) {
            if (body.contains(" or ")) add(DRUGS, id, lines);
            return add(IMPAIRMENT, id, lines);
        }
        var limit = ALCOHOL_LIMIT.matcher(body);
        if (limit.matches()) {
            if (limit.group(2) != null) add(DRUGS, id, lines);
            body = limit.group(1).strip();
        }
        var threshold = BAC.matcher(body);
        if (!threshold.matches()) return false;
        String operator = threshold.group(1).contains("at least") || threshold.group(1).equals(">=") ? ">=" : ">";
        String unit = threshold.group(3) == null ? "" : threshold.group(3).replaceAll("p(?:er mille|romille)", "‰");
        if (bac != null) lines.issues.add("duplicate or conflicting policyholder BAC exclusion");
        else bac = new BacExclusion(id, operator, new BigDecimal(threshold.group(2).replace(',', '.')),
                unit, body.contains("policyholder"));
        if (threshold.group(4) != null) add(DRUGS, id, lines);
        return true;
    }

    private boolean add(Rule rule, String id, Lines lines) {
        if (clauses.putIfAbsent(rule, id) != null) lines.issues.add("duplicate or conflicting " + rule + " clause");
        if (clauses.containsKey(ALL_TRACK) && clauses.containsKey(PERMIT_RECREATIONAL)) {
            lines.issues.add("conflicting track provisions");
        }
        return true;
    }
}
