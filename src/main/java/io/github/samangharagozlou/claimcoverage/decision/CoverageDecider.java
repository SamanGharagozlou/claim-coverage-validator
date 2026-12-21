package io.github.samangharagozlou.claimcoverage.decision;

import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.ClauseAssessment;
import io.github.samangharagozlou.claimcoverage.llm.ClaimAnalysis.Status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.decision.Verdict.*;

/**
 * Turns the model's findings into a decision. Deterministic: the same documents and findings
 * always give the same verdict. The model's statements count only after their quotes are
 * verified; numbers are compared here, never by the model.
 *
 * <p>Order of rules:
 * <ol>
 *   <li>Claim names a different policy: {@link PolicyMismatchException} (HTTP 422).</li>
 *   <li>Incident date outside the coverage period: NOT_COVERED.</li>
 *   <li>A verified exclusion applies: NOT_COVERED.</li>
 *   <li>Any unclear exclusion, unverified quote, unassessed article or missing fact: UNCERTAIN.</li>
 *   <li>No coverage clause applies: NOT_COVERED (flagged for review).</li>
 *   <li>Some loss items excluded, others covered: PARTIAL. Otherwise COVERED.</li>
 * </ol>
 */
public final class CoverageDecider {
    private static final Pattern ARTICLE = Pattern.compile("(?i)\\bArt(?:icle|ikel|\\.)?\\s*(\\d+(?:\\.\\d+)+|\\d+)");
    private static final Pattern ARTICLE_ID = Pattern.compile("\\d+(?:\\.\\d+)*");

    public record Documents(String policyId, String policyText, String claimId, String claimText) {}

    /** Working state for one exclusion while rules are applied. */
    private static final class Finding {
        final String article;
        Status status;
        String reason;
        final List<Evidence> evidence = new ArrayList<>();

        Finding(String article, Status status, String reason) {
            this.article = article;
            this.status = status;
            this.reason = reason;
        }

        void unclear(String why) {
            status = Status.UNCLEAR;
            reason = why + " " + reason;
        }
    }

    public Verdict decide(Documents docs, ClaimAnalysis analysis, Trace trace) {
        var policy = new QuoteVerifier(docs.policyText());
        var claim = new QuoteVerifier(docs.claimText());
        var problems = new ArrayList<String>(); // block a confident answer: UNCERTAIN
        var doubts = new ArrayList<String>();   // do not block, but lower confidence and ask for review

        checkPolicyNumbers(analysis, policy, claim, doubts);

        // Coverage period.
        LocalDate incident = date(analysis.claim().incidentDate().value(), analysis.claim().incidentDate().quote(), claim);
        var period = analysis.policy().period();
        LocalDate start = date(period.start(), period.quote(), policy);
        LocalDate end = date(period.end(), period.quote(), policy);
        if (incident == null) problems.add("The incident date could not be verified from the claim.");
        else if (start == null || end == null) problems.add("The coverage period could not be verified from the policy.");
        else if (incident.isBefore(start) || incident.isAfter(end)) {
            return new Verdict(Decision.NOT_COVERED, List.of(), List.of(), null,
                    List.of(new Evidence(Source.POLICY, docs.policyId(), null, period.quote()),
                            new Evidence(Source.CLAIM, docs.claimId(), null, analysis.claim().incidentDate().quote())),
                    Confidence.HIGH,
                    List.of("The incident date " + incident + " is outside the coverage period " + start + " to " + end + "."),
                    false, trace);
        }

        // Completeness: every numbered article in the policy must have been assessed.
        Set<String> policyArticles = articles(docs.policyText());
        var assessed = new TreeSet<String>();
        analysis.coverages().forEach(c -> assessed.add(articleId(c.article())));
        analysis.exclusions().forEach(e -> assessed.add(articleId(e.article())));
        var missing = new TreeSet<>(policyArticles);
        missing.removeAll(assessed);
        if (!missing.isEmpty()) problems.add("The model did not assess article(s) " + String.join(", ", missing) + ".");
        if (policyArticles.isEmpty()) doubts.add("The policy has no numbered articles, so completeness could not be checked.");

        Map<String, Finding> exclusions = exclusions(docs, analysis, policy, claim, policyArticles);
        applyThresholds(docs, analysis, policy, claim, exclusions);

        var applying = exclusions.values().stream().filter(f -> f.status == Status.APPLIES).toList();
        var unclear = exclusions.values().stream().filter(f -> f.status == Status.UNCLEAR).toList();
        var listed = new ArrayList<Clause>();
        exclusions.values().stream().filter(f -> f.status != Status.DOES_NOT_APPLY)
                .forEach(f -> listed.add(new Clause(f.article, f.status.name(), f.reason)));

        // A verified exclusion decides the claim.
        if (!applying.isEmpty()) {
            var evidence = new LinkedHashSet<Evidence>();
            applying.forEach(f -> evidence.addAll(f.evidence));
            var notes = new ArrayList<String>();
            applying.forEach(f -> notes.add("Article " + f.article + " applies: " + f.reason));
            unclear.forEach(f -> notes.add("Article " + f.article + " may also apply: " + f.reason));
            notes.addAll(problems);
            notes.addAll(doubts);
            boolean clean = problems.isEmpty() && doubts.isEmpty() && unclear.isEmpty();
            return new Verdict(Decision.NOT_COVERED, List.of(), listed, null, List.copyOf(evidence),
                    clean ? Confidence.HIGH : Confidence.LOW, notes, !clean, trace);
        }

        // Coverage clauses.
        var covering = new ArrayList<ClauseAssessment>();
        var unclearCoverage = new ArrayList<String>();
        for (var c : analysis.coverages()) {
            if (c.status() == Status.DOES_NOT_APPLY) continue;
            boolean verified = policy.contains(c.policyQuote()) && claim.contains(c.claimQuote());
            if (c.status() == Status.APPLIES && verified) covering.add(c);
            else unclearCoverage.add(articleId(c.article()));
        }

        if (!problems.isEmpty() || !unclear.isEmpty() || (covering.isEmpty() && !unclearCoverage.isEmpty())) {
            var evidence = new LinkedHashSet<Evidence>();
            unclear.forEach(f -> evidence.addAll(f.evidence));
            var notes = new ArrayList<String>();
            unclear.forEach(f -> notes.add("Article " + f.article + " may apply: " + f.reason));
            if (covering.isEmpty() && !unclearCoverage.isEmpty()) {
                notes.add("It is not clear which coverage applies (article(s) " + String.join(", ", unclearCoverage) + ").");
            }
            notes.addAll(problems);
            notes.addAll(doubts);
            return uncertain(listed, List.copyOf(evidence), notes, trace);
        }

        if (covering.isEmpty()) {
            var notes = new ArrayList<String>(List.of("No coverage clause of the policy applies to this loss."));
            notes.addAll(doubts);
            return new Verdict(Decision.NOT_COVERED, List.of(), listed, null, List.of(), Confidence.LOW, notes, true, trace);
        }

        // Loss items: everything covered, some excluded (PARTIAL), or unclear.
        var excludedItems = new ArrayList<String>();
        var unclearItems = new ArrayList<String>();
        var coveredItems = new ArrayList<String>();
        for (var item : analysis.lossItems()) {
            var status = claim.contains(item.claimQuote()) ? item.status() : ClaimAnalysis.LossStatus.UNCLEAR;
            switch (status) {
                case COVERED -> coveredItems.add(item.item());
                case EXCLUDED -> excludedItems.add(item.item() + " (" + item.reason() + ")");
                case UNCLEAR -> unclearItems.add(item.item());
            }
        }
        var coverageClauses = covering.stream()
                .map(c -> new Clause(articleId(c.article()), "APPLIES", c.reason())).toList();
        var evidence = new LinkedHashSet<Evidence>();
        for (var c : covering) {
            evidence.add(new Evidence(Source.POLICY, docs.policyId(), articleId(c.article()), c.policyQuote()));
            evidence.add(new Evidence(Source.CLAIM, docs.claimId(), articleId(c.article()), c.claimQuote()));
        }
        if (!unclearItems.isEmpty()) {
            var notes = new ArrayList<String>(List.of("It is not clear whether these items are covered: "
                    + String.join(", ", unclearItems) + "."));
            notes.addAll(doubts);
            return uncertain(coverageClauses, List.copyOf(evidence), notes, trace);
        }
        if (!excludedItems.isEmpty() && coveredItems.isEmpty()) {
            var notes = new ArrayList<String>(List.of(
                    "All loss items are marked excluded, but no exclusion applies. A human must check this."));
            notes.addAll(doubts);
            return uncertain(coverageClauses, List.copyOf(evidence), notes, trace);
        }

        var notes = new ArrayList<String>();
        Decision decision = Decision.COVERED;
        if (!excludedItems.isEmpty()) {
            decision = Decision.PARTIAL;
            notes.add("Covered: " + String.join(", ", coveredItems) + ". Not covered: " + String.join("; ", excludedItems) + ".");
        }
        Money deductible = deductible(docs, analysis, policy, claim, evidence, notes, doubts);
        notes.addAll(doubts);
        boolean clean = doubts.isEmpty() && deductible != null;
        return new Verdict(decision, coverageClauses, listed, deductible, List.copyOf(evidence),
                clean ? Confidence.HIGH : Confidence.LOW, notes, !clean, trace);
    }

    /** A verdict for cases where the system cannot reach a reliable conclusion. */
    public static Verdict uncertain(List<Clause> exclusions, List<Evidence> evidence, List<String> notes, Trace trace) {
        return new Verdict(Decision.UNCERTAIN, List.of(), exclusions, null, evidence, Confidence.LOW, notes, true, trace);
    }

    private static void checkPolicyNumbers(ClaimAnalysis analysis, QuoteVerifier policy, QuoteVerifier claim,
                                           List<String> doubts) {
        var p = analysis.policy().policyNumber();
        var c = analysis.claim().policyNumber();
        boolean policyOk = policy.contains(p.quote()) && grounded(p.value(), p.quote());
        boolean claimOk = claim.contains(c.quote()) && grounded(c.value(), c.quote());
        if (policyOk && claimOk) {
            if (!canonical(p.value()).equals(canonical(c.value()))) throw new PolicyMismatchException();
        } else {
            doubts.add("The policy number could not be matched between the claim and the policy.");
        }
    }

    private static boolean grounded(String value, String quote) {
        return !value.isBlank() && canonical(quote).contains(canonical(value));
    }

    private static String canonical(String text) {
        return text.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /** Verified exclusion findings, keyed by article. Unverified statements become UNCLEAR. */
    private static Map<String, Finding> exclusions(Documents docs, ClaimAnalysis analysis, QuoteVerifier policy,
                                                   QuoteVerifier claim, Set<String> policyArticles) {
        var result = new LinkedHashMap<String, Finding>();
        for (var e : analysis.exclusions()) {
            String article = articleId(e.article());
            var finding = new Finding(article, e.status(), e.reason().strip());
            boolean policyOk = policy.contains(e.policyQuote())
                    && (policyArticles.isEmpty() || policyArticles.contains(article));
            boolean claimOk = e.claimQuote().isBlank() || claim.contains(e.claimQuote());
            if (!policyOk) finding.unclear("The exclusion text could not be verified in the policy.");
            else if (!claimOk) finding.unclear("The claim quote could not be verified.");
            else if (e.status() == Status.APPLIES && e.claimQuote().isBlank()) {
                finding.unclear("The model said this applies but quoted no claim text.");
            }
            if (policyOk) finding.evidence.add(new Evidence(Source.POLICY, docs.policyId(), article, e.policyQuote()));
            if (claimOk && !e.claimQuote().isBlank()) {
                finding.evidence.add(new Evidence(Source.CLAIM, docs.claimId(), article, e.claimQuote()));
            }
            var previous = result.get(article);
            if (previous == null || severity(finding.status) > severity(previous.status)) result.put(article, finding);
        }
        return result;
    }

    private static int severity(Status status) {
        return switch (status) {
            case DOES_NOT_APPLY -> 0;
            case UNCLEAR -> 1;
            case APPLIES -> 2;
        };
    }

    /**
     * Numeric limits are compared in code. A verified measurement of the policyholder above
     * the limit makes the exclusion apply, whatever the model said. A value above the limit
     * whose owner or unit is unclear makes the exclusion UNCLEAR.
     */
    private static void applyThresholds(Documents docs, ClaimAnalysis analysis, QuoteVerifier policy,
                                        QuoteVerifier claim, Map<String, Finding> exclusions) {
        for (var t : analysis.thresholds()) {
            if (t.observed().isBlank()) continue; // No number: the model's UNCLEAR/DOES_NOT_APPLY stands.
            String article = articleId(t.article());
            var finding = exclusions.computeIfAbsent(article, a -> new Finding(a, Status.DOES_NOT_APPLY,
                    "A numeric limit in this article was checked."));
            BigDecimal limit = QuoteVerifier.decimal(t.limit());
            BigDecimal observed = QuoteVerifier.decimal(t.observed());
            boolean limitOk = limit != null && policy.contains(t.policyQuote())
                    && QuoteVerifier.quoteStatesNumber(t.policyQuote(), limit);
            boolean observedOk = observed != null && claim.contains(t.claimQuote())
                    && QuoteVerifier.quoteStatesNumber(t.claimQuote(), observed);
            if (!limitOk || !observedOk) {
                finding.unclear("The measured value or the limit for " + t.measure() + " could not be verified.");
                continue;
            }
            int cmp = observed.compareTo(limit);
            boolean met = switch (t.operator()) {
                case GT -> cmp > 0;
                case GTE -> cmp >= 0;
                case LT -> cmp < 0;
                case LTE -> cmp <= 0;
            };
            String comparison = t.measure() + " " + observed.toPlainString() + " against the limit "
                    + symbol(t.operator()) + " " + limit.toPlainString();
            boolean attributable = t.subject() == ClaimAnalysis.Subject.POLICYHOLDER
                    && t.sameUnit() == ClaimAnalysis.Answer.YES;
            if (met && attributable) {
                finding.status = Status.APPLIES;
                finding.reason = "Checked in code: " + comparison + " meets the exclusion.";
                finding.evidence.clear();
                finding.evidence.add(new Evidence(Source.POLICY, docs.policyId(), article, t.policyQuote()));
                finding.evidence.add(new Evidence(Source.CLAIM, docs.claimId(), article, t.claimQuote()));
            } else if (met && t.subject() == ClaimAnalysis.Subject.POLICYHOLDER && finding.status == Status.APPLIES) {
                // The unit is not confirmed, but the number and the model's reading agree.
                finding.reason = "Checked in code: " + comparison + " meets the exclusion (unit not confirmed). "
                        + finding.reason;
                finding.evidence.add(new Evidence(Source.CLAIM, docs.claimId(), article, t.claimQuote()));
            } else if (met) {
                finding.unclear(comparison + " meets the limit, but it is unclear whether this is the "
                        + "policyholder's measurement in the policy's unit.");
                finding.evidence.add(new Evidence(Source.CLAIM, docs.claimId(), article, t.claimQuote()));
            } else if (finding.status == Status.APPLIES && attributable) {
                // The model says it applies, but the number does not. Another trigger in the same
                // article (for example a controlled substance) may exist: a human decides.
                finding.unclear("Checked in code: " + comparison + " does not meet the limit, "
                        + "but the model still found the exclusion applies.");
            }
        }
    }

    private static String symbol(ClaimAnalysis.Operator operator) {
        return switch (operator) {
            case GT -> ">";
            case GTE -> ">=";
            case LT -> "<";
            case LTE -> "<=";
        };
    }

    /**
     * The standard deductible, waived to zero only when every waiver fact is YES with verified
     * quotes. Any NO keeps the standard deductible. UNKNOWN gives null and a review flag.
     */
    private static Money deductible(Documents docs, ClaimAnalysis analysis, QuoteVerifier policy, QuoteVerifier claim,
                                    Set<Evidence> evidence, List<String> notes, List<String> doubts) {
        var stated = analysis.policy().deductible();
        BigDecimal amount = QuoteVerifier.decimal(stated.amount());
        String currency = stated.currency().strip().toUpperCase(Locale.ROOT);
        boolean currencyOk = currency.matches("[A-Z]{3}");
        boolean amountOk = amount != null && currencyOk && policy.contains(stated.quote())
                && QuoteVerifier.quoteStatesNumber(stated.quote(), amount);
        String condition = analysis.policy().waiverCondition();

        if (!condition.isBlank()) {
            if (!policy.contains(condition)) {
                doubts.add("A deductible waiver condition was reported but could not be verified in the policy.");
                return null;
            }
            var w = analysis.waiver();
            var answers = List.of(w.notAtFault(), w.thirdPartyIdentified(), w.thirdPartyInsured());
            boolean quotesOk = !w.claimQuotes().isEmpty() && w.claimQuotes().stream().allMatch(claim::contains);
            if (answers.stream().allMatch(a -> a == ClaimAnalysis.Answer.YES) && quotesOk && currencyOk) {
                evidence.add(new Evidence(Source.POLICY, docs.policyId(), null, condition));
                w.claimQuotes().forEach(q -> evidence.add(new Evidence(Source.CLAIM, docs.claimId(), null, q)));
                notes.add("Deductible waived: the policyholder is not at fault and the third party is identified and insured.");
                return new Money(BigDecimal.ZERO.setScale(amount == null ? 2 : amount.scale()), currency);
            }
            if (answers.contains(ClaimAnalysis.Answer.NO) && quotesOk) {
                notes.add("The deductible waiver condition is not met.");
            } else {
                doubts.add("The deductible may be waived, but the claim does not establish fault, "
                        + "identity and insurance of the third party. A human must confirm the deductible.");
                return null;
            }
        }
        if (!amountOk) {
            doubts.add("The standard deductible could not be verified from the policy.");
            return null;
        }
        evidence.add(new Evidence(Source.POLICY, docs.policyId(), null, stated.quote()));
        return new Money(amount, currency);
    }

    /** Verified ISO date whose year appears in the quote; null otherwise. */
    private static LocalDate date(String value, String quote, QuoteVerifier document) {
        if (value == null || value.isBlank() || !document.contains(quote)) return null;
        try {
            LocalDate date = LocalDate.parse(value.strip());
            return quote.contains(String.valueOf(date.getYear())) ? date : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static Set<String> articles(String policyText) {
        var found = new TreeSet<String>();
        var matcher = ARTICLE.matcher(policyText);
        while (matcher.find()) found.add(matcher.group(1));
        return found;
    }

    static String articleId(String article) {
        var matcher = ARTICLE_ID.matcher(article);
        return matcher.find() ? matcher.group() : article.strip();
    }
}
