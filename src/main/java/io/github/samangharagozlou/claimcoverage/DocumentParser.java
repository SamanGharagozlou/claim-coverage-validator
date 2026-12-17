package io.github.samangharagozlou.claimcoverage;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

final class DocumentParser {
    static final String DECIMAL = "\\d+(?:[.,]\\d+)?";
    static final String UNIT = "(?:‰|%|g/l|mg/l|per mille|promille)";
    private static final String REFERENCE = "Policy (?:number|no\\.?|reference|id|#): ?(.*)";
    private static final List<DateTimeFormatter> DATES =
            List.of("uuuu-MM-dd", "d MMMM uuuu", "d MMM uuuu", "MMMM d uuuu", "MMM d uuuu")
                    .stream().map(p -> new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p)
                            .toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)).toList();

    Policy policy(Document document) {
        Lines lines = new Lines(document);
        String reference = lines.read("policy number", REFERENCE, m -> m.group(1));
        return new PolicyParser().parse(lines, reference);
    }

    Claim claim(Document document) {
        Lines lines = new Lines(document);
        String reference = lines.read("policy number", REFERENCE, m -> m.group(1));
        LocalDate incident = lines.read("incident date",
                "(?:incident date|date of (?:the )?(?:incident|accident|loss)|accident date|loss date): (.+)",
                m -> date(m.group(1)));
        return new ClaimParser().parse(lines, reference, incident);
    }

    static LocalDate date(String input) {
        String text = input.replace(",", "").replaceAll("(?i)(\\d)(?:st|nd|rd|th)\\b", "$1");
        for (var format : DATES) {
            try {
                return LocalDate.parse(text, format);
            } catch (DateTimeParseException ignored) {
                // Try the next supported calendar format.
            }
        }
        throw new DateTimeParseException("Invalid calendar date", input, 0);
    }

    static Pattern pattern(String expression) {
        return Pattern.compile(expression, Pattern.CASE_INSENSITIVE);
    }

    // A heading or an unrelated product must not hide a qualification on cover.
    private static final Pattern CONDITION = pattern("\\b(?:exclu\\w*|exception\\w*|except|unless|only|limit\\w*|"
            + "restrict\\w*|condition\\w*|subject to|void\\w*|invalid\\w*|suspend\\w*|cancel\\w*|require\\w*|"
            + "must|without|ineligible|prohibit\\w*|denied|if|not|unavailable|waiv\\w*|deductible|excess)\\b");

    static boolean hasCondition(String text) {
        return CONDITION.matcher(text).find();
    }

    // One logical passage can span several physical lines. Quotes never come from the normalized text.
    record Passage(String text, int start, int end) {}

    static final class Lines {
        private static final Pattern SECTION = pattern("(?:\\d+\\.? )?(?:coverages?(?: [a-z]+)?|covered risks|exclusions?|"
                + "special conditions?|policy details|claim details|incident details|general information):?");
        private static final Pattern LABEL = pattern("[\\p{L} .()/#-]{1,60}:.*");
        private static final Pattern ITEM = pattern("(?:[-*•] |(?:article |art\\. )?\\d+(?:\\.\\d+)*(?:[.): -]|$)|article ).*");
        private static final Pattern ADMIN = pattern("(?:(?:insured |policyholder(?:'s)? |claimant )?"
                + "(?:name|address|postal code|phone|email|telephone|date of birth)|policyholder|insured|claimant|"
                + "policy holder|coverage (?:type|level)|(?:annual|monthly) premium|"
                + "claim (?:number|id|reference)|vehicle(?: registration| details)?|license plate|registration number|"
                + "insurer|contact|time of incident|report date|date reported|premium|broker|branch|"
                + "document reference|billing reference|office|(?:insurer )?file (?:number|code)|administrative reference|"
                + "processing cent(?:re|er)):.*");
        private static final Pattern TITLE = pattern("(?:(?:motor|car|auto|vehicle) )?(?:insurance )?"
                + "(?:policy(?: document| schedule)?|claim(?: report| form)?|accident report)");
        private final Document document;
        private final String[] originals;
        private final String[] normalized;
        final List<Evidence> evidence = new ArrayList<>();
        final List<String> issues = new ArrayList<>();

        Lines(Document document) {
            this.document = document;
            originals = document.text().split("\\R");
            normalized = new String[originals.length];
            for (int i = 0; i < originals.length; i++) {
                normalized[i] = originals[i].replaceAll("\\h+", " ").strip()
                        .replace('’', '\'').replace('–', '-').replace('—', '-')
                        .replaceAll("(?<!\\d) ?: ?", ": ").replaceAll(" ?(>=|>) ?", " $1 ").strip();
            }
        }

        <T> T read(String field, String expression, Function<MatchResult, T> extract) {
            Pattern regex = pattern(expression);
            int matches = 0;
            T value = null;
            for (int i = 0; i < normalized.length; i++) {
                var match = regex.matcher(normalized[i]);
                if (!match.matches()) continue;
                matches++;
                cite(new Passage(normalized[i], i, i), field);
                normalized[i] = "";
                try {
                    value = extract.apply(match);
                } catch (DateTimeParseException invalid) {
                    issues.add("invalid " + field);
                }
            }
            if (matches == 0) issues.add("missing " + field);
            if (matches > 1) {
                issues.add("duplicate or conflicting " + field);
                return null;
            }
            return value;
        }

        List<Passage> passages() {
            var result = new ArrayList<Passage>();
            for (int i = 0; i < normalized.length; i++) {
                String line = normalized[i];
                if (line.isBlank() || TITLE.matcher(line).matches()) continue;
                if (ADMIN.matcher(line).matches()) {
                    boolean planField = document.source() == Source.POLICY
                            && line.matches("(?i)(?:coverage (?:type|level)|(?:(?:annual|monthly) )?premium):.*");
                    if (!planField || !hasCondition(line)) continue;
                }
                if (i == 0 && line.matches("(?i)[\\p{L} &-]*\\b(?:policy|claim|insurance)\\b[\\p{L} &-]*")
                        && !hasCondition(line) && !line.matches("(?i).*cover.*")) continue;
                int start = i;
                if (!SECTION.matcher(line).matches()) {
                    StringBuilder text = new StringBuilder(line);
                    while (i + 1 < normalized.length && continues(normalized[i], normalized[i + 1])) {
                        text.append(' ').append(normalized[++i]);
                    }
                    line = text.toString().strip().replaceAll(" +", " ");
                }
                result.add(new Passage(line, start, i));
            }
            return result;
        }

        private boolean continues(String previous, String next) {
            if (previous.matches("(?i).*(?:>|>=|above|exceeding|at|was|of|bac)")
                    && next.matches(DECIMAL + " *" + UNIT + "?.*")) return true;
            if (next.isBlank() || LABEL.matcher(next).matches() || SECTION.matcher(next).matches()
                    || TITLE.matcher(next).matches() || ITEM.matcher(next).matches()) return false;
            if (previous.endsWith(".") || previous.endsWith("!") || previous.endsWith("?")) return false;
            return !LABEL.matcher(previous).matches() || previous.endsWith(":")
                    || previous.matches("(?i)(?:article |description|narrative|details|report|police|statement).*");
        }

        void cite(Passage passage, String field) {
            for (int i = passage.start(); i <= passage.end(); i++) {
                evidence.add(new Evidence(document.id(), document.source(), field, originals[i], i + 1));
            }
        }

        void unsupported(Passage passage) {
            issues.add("unsupported " + document.source() + " line " + (passage.start() + 1));
            cite(passage, "unrecognized");
        }
    }
}
