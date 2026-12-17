package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

final class DocumentParser {
    private static final String ARTICLE = "Article (?<article>\\w[\\w.]*) *- *";
    private static final String NUMBER = "(?<level>\\d+(?:\\.\\d+)?)";
    private static final String OBSERVATION = "Police observation: The ";
    private static final String BAC = "['’]s BAC was " + NUMBER + "\\.?";

    Policy policy(Document document) {
        Lines lines = new Lines(document);
        String reference = lines.reference();
        Period period = lines.read("coverage period", "Coverage period: (\\S+) to (\\S+)",
                m -> new Period(LocalDate.parse(m.group(1)), LocalDate.parse(m.group(2))));
        Money deductible = lines.read("deductible", "Deductible: EUR (\\d+(?:\\.\\d{1,2})?)",
                m -> new Money(new BigDecimal(m.group(1)).setScale(2), "EUR"));
        String grant = lines.read("collision grant",
                ARTICLE + "Collision damage to the insured vehicle is covered\\.?", DocumentParser::article);
        BacExclusion exclusion = lines.read("policyholder BAC exclusion",
                ARTICLE + "Excluded if the policyholder was driving with BAC (?<operator>>=|>) " + NUMBER + "\\.?",
                m -> new BacExclusion(article(m), m.group("operator"), new BigDecimal(m.group("level"))));
        return new Policy(reference, period, deductible, grant, exclusion, lines.evidence, lines.finish());
    }

    Claim claim(Document document) {
        Lines lines = new Lines(document);
        String reference = lines.reference();
        LocalDate date = lines.read("incident date", "Incident date: (\\S+)", m -> LocalDate.parse(m.group(1)));
        IncidentType type = lines.fact("incident type", "Incident type: Collision",
                IncidentType.COLLISION, IncidentType.UNKNOWN);
        DamagedProperty damage = lines.fact("damage", "Damage: Insured vehicle",
                DamagedProperty.INSURED_VEHICLE, DamagedProperty.UNKNOWN);
        Driver driver = lines.fact("policyholder as driver", "Driver: Policyholder",
                Driver.POLICYHOLDER, Driver.UNKNOWN);
        // Third-party observations cannot establish the policyholder's measurement.
        lines.acceptThirdPartyObservations();
        BigDecimal bac = lines.read("policyholder BAC", OBSERVATION + "policyholder" + BAC,
                m -> new BigDecimal(m.group("level")));
        return new Claim(reference, date, type, damage, driver, bac, lines.evidence, lines.finish());
    }

    private static String article(MatchResult match) {
        return "Article " + match.group("article");
    }

    private static final class Lines {
        private final Document document;
        private final String[] originals;
        private final String[] remaining;
        private final List<Evidence> evidence = new ArrayList<>();
        private final List<String> issues = new ArrayList<>();

        Lines(Document document) {
            this.document = document;
            originals = document.text().split("\\R");
            remaining = new String[originals.length];
            for (int i = 0; i < originals.length; i++) {
                remaining[i] = originals[i].replaceAll("\\h+", " ").strip()
                        .replaceAll(" ?: ?", ": ").replaceAll(" ?(>=|>) ?", " $1 ");
            }
        }

        String reference() {
            // Count every labelled line, including blank or malformed alternatives.
            return read("policy number", "Policy number: ?(.*)", m -> m.group(1));
        }

        <T> T fact(String field, String expression, T recognized, T unknown) {
            T value = read(field, expression, m -> recognized);
            return value == null ? unknown : value;
        }

        void acceptThirdPartyObservations() {
            Pattern thirdParty = Pattern.compile(OBSERVATION + "third party" + BAC, Pattern.CASE_INSENSITIVE);
            for (int i = 0; i < remaining.length; i++) {
                if (thirdParty.matcher(remaining[i]).matches()) {
                    cite(i, "third-party BAC");
                }
            }
        }

        // Match a whole line before extracting a value. Never silently choose between duplicates.
        <T> T read(String field, String expression, Function<MatchResult, T> extract) {
            Pattern pattern = Pattern.compile(expression, Pattern.CASE_INSENSITIVE);
            int matches = 0;
            T value = null;
            for (int i = 0; i < remaining.length; i++) {
                var match = pattern.matcher(remaining[i]);
                if (!match.matches()) {
                    continue;
                }
                matches++;
                cite(i, match.namedGroups().containsKey("article") ? article(match) : field);
                try {
                    value = extract.apply(match);
                } catch (DateTimeParseException invalidDate) {
                    issues.add("invalid " + field);
                }
            }
            if (matches == 0) {
                issues.add("missing " + field);
            } else if (matches > 1) {
                issues.add("duplicate or conflicting " + field);
                return null;
            }
            return value;
        }

        private void cite(int index, String field) {
            evidence.add(new Evidence(document.id(), document.source(), field, originals[index], index + 1));
            remaining[index] = "";
        }

        List<String> finish() {
            for (int i = 0; i < remaining.length; i++) {
                if (!remaining[i].isBlank()) {
                    issues.add("unsupported " + document.source() + " line " + (i + 1));
                    cite(i, "unrecognized");
                }
            }
            return List.copyOf(issues);
        }
    }
}
