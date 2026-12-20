package io.github.samangharagozlou.claimcoverage;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;
import static io.github.samangharagozlou.claimcoverage.DocumentParser.*;

/** Accumulates indirect evidence across a single report. Never establishes a denial by itself. */
final class DeliveryEvidence {
    private static final Pattern FEE = pattern("^(?:i (?:run|own|operate) [^.;]{1,90} and |i )"
            + "charge(?:d)? (?:my |a )?(?:clients?|customers?|buyers?) (?:a |an )?delivery fee\\b");
    private static final Pattern JOURNEY = pattern("\\bi (?:was (?:taking|bringing|transporting|delivering)"
            + "|took|brought|transported|delivered) [^.;]{1,70} to (?:a |the |my )?(?:buyer|customer|client)\\b");
    private static final Pattern SHIFT = pattern("^i was (?:on |working |in the middle of )(?:a |my )?"
            + "(?:[\\p{L}-]+ ){0,2}delivery shift\\b[^.;]{0,40}\\bpaid per (?:delivery|drop|order)\\b");
    private static final Pattern PERMISSION = pattern("^(?:(?:last|this) (?:spring|summer|autumn|winter) )?"
            + "(?:my|the) insurer (?:sent|gave|issued) me a written endorsement for "
            + "(?:delivery work|(?:the |my )?(?:shop )?deliveries),? (?:dated|on) "
            + "(\\d{1,2} [a-z]+ \\d{4}|\\d{4}-\\d{2}-\\d{2})(?:,? and i have the letter)?[.;]?$");
    private static final Pattern HISTORICAL = pattern("\\b(?:previously|formerly|used to|last (?:week|month|year)|"
            + "yesterday|years? ago)\\b");
    private static final Pattern QUALIFIED = pattern("\\b(?:expired|revoked|withdrawn|rescinded|cancelled|"
            + "canceled|void|invalid|disputed|pending|refused|lapsed|suspended|no longer valid)\\b");

    private Passage fee;
    private Passage trip;
    private Passage shift;
    private LocalDate issued;
    private boolean disputed;

    boolean observe(String statement, Passage source) {
        if (QUALIFIED.matcher(statement).find()) disputed = true;
        var permission = PERMISSION.matcher(statement);
        if (permission.matches()) {
            if (issued != null) disputed = true;
            try {
                issued = date(permission.group(1));
            } catch (DateTimeParseException invalid) {
                disputed = true;
            }
            return true;
        }
        if (statement.matches(".*\\b(?:endorsement|written (?:permission|approval))\\b.*"
                + "\\b(?:unknown|unclear|uncertain|unconfirmed)\\b.*")) disputed = true;
        if (HISTORICAL.matcher(statement).find()) return false;
        boolean priced = FEE.matcher(statement).find();
        boolean journey = JOURNEY.matcher(statement).find();
        boolean onShift = SHIFT.matcher(statement).find();
        if (priced) fee = source;
        if (journey) trip = source;
        if (onShift) shift = source;
        return priced || journey || onShift;
    }

    void resolve(LocalDate incident, Set<Fact> facts, List<ExclusionSignal> signals) {
        if (shift == null && fee == null && trip == null) return;
        if (shift == null && (fee == null || trip == null)) {
            if (!facts.contains(PAID_DELIVERY)) {
                signals.add(new ExclusionSignal(Rule.COMMERCIAL, fee == null ? trip : fee,
                        "verify whether this trip involved paid delivery"));
            }
            return;
        }
        // A dated delivery endorsement cannot authorize a different commercial activity.
        if (issued != null && incident != null && issued.isBefore(incident) && !disputed
                && !facts.contains(NO_ENDORSEMENT)) {
            facts.add(DELIVERY_PERMISSION);
            return;
        }
        Passage source = shift == null ? trip : shift;
        String reason = "verify paid delivery and prior written endorsement";
        if (shift == null && !fee.equals(trip)) reason += " with fee evidence on claim line " + (fee.start() + 1);
        signals.add(new ExclusionSignal(Rule.COMMERCIAL, source, reason));
    }
}
