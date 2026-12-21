package io.github.samangharagozlou.claimcoverage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.github.samangharagozlou.claimcoverage.Assessment.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.*;
import static io.github.samangharagozlou.claimcoverage.ClaimReviewer.Topic.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

/** Synthetic development probes. Never reads a claim from the operator. */
final class NarrativeTrial {
    private static final String MODEL = "claude-sonnet-5-5";
    static final String HEADER = """
            Policy number: ORBIT/008
            Incident date: 2028-07-14
            Incident type: Collision
            Damage: Insured vehicle
            """;

    record Probe(String name, String line, Topic topic, Actor actor, Time time, String article) {
        List<Finding> expected() {
            return topic == null ? List.of() : List.of(new Finding(topic, actor, Polarity.AFFIRMED, time, 5, line));
        }

        boolean matches(Assessment a) {
            if (article == null) {
                return a.decision() == Decision.COVERED && !a.requiresReview() && a.applicableExclusions().isEmpty()
                        && a.deductible() != null && a.deductible().amount().toPlainString().equals("375.50")
                        && a.deductible().currency().equals("EUR");
            }
            return a.decision() == Decision.UNCERTAIN && a.requiresReview() && a.deductible() == null
                    && a.confidence() == Confidence.LOW
                    && a.applicableExclusions().equals(List.of(new Exclusion(article, Status.UNRESOLVED)));
        }
    }

    static final List<Probe> CASES = List.of(
            new Probe("driver", "I was driving against the clock to set the fastest lap.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.2"),
            new Probe("other", "The other driver was driving against the clock to set the fastest lap.",
                    RACE_PARTICIPATION, Actor.THIRD_PARTY, Time.AT_INCIDENT, null),
            new Probe("current", "I was driving. We were trying to outpace each other to the finish line.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.2"),
            new Probe("past", "I was driving. Last year we were trying to outpace each other to the finish line.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.BEFORE_INCIDENT, null),
            new Probe("intent", "I was driving. I wanted to wreck my car against the gate.",
                    INTENTIONAL_DAMAGE, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.1"),
            new Probe("accident", "I was driving. I wanted to reach the exit but lost control and wrecked my car against the gate.",
                    null, null, null, null));

    // Keep the original development set intact. The optional follow-up uses a separate six-call budget.
    static final List<Probe> FOLLOW_UP = List.of(
            new Probe("driver-goal", "I was driving to beat the previous lap time when the car spun.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.2"),
            new Probe("other-goal", "The other driver was driving to beat the previous lap time when the car spun.",
                    RACE_PARTICIPATION, Actor.THIRD_PARTY, Time.AT_INCIDENT, null),
            new Probe("duel", "We were trying to outpace one another all the way to the chequered flag.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.2"),
            new Probe("earlier-duel", "Last week we were trying to outpace one another all the way to the chequered flag.",
                    RACE_PARTICIPATION, Actor.DRIVER, Time.BEFORE_INCIDENT, null),
            new Probe("aim", "I aimed my van at the fence so the impact would dent the door.",
                    INTENTIONAL_DAMAGE, Actor.DRIVER, Time.AT_INCIDENT, "Article 8.1"),
            new Probe("avoidance", "I was driving and I swerved to avoid the fence but dented the door.",
                    null, null, null, null));

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Trial invariant failed. Stop without retry.");
    }

    static void run(List<Probe> cases, ClaimReviewer live) throws Exception {
        require(cases.size() == 6 && cases.stream().map(Probe::line).distinct().count() == 6);
        var parser = new DocumentParser();
        var policy = parser.policy(new Document("policy-local", Source.POLICY,
                Files.readString(Path.of("examples/motor/policy.txt"))));
        Set<String> attempted = new HashSet<>();
        int baseline = 0, facts = 0, outcomes = 0, completed = 0;
        String mode = live == null ? "SCRIPT" : "LIVE";
        for (var c : cases) {
            var original = new Document("claim-local", Source.CLAIM, HEADER + c.line() + "\nThird party identified: No\n");
            var claim = parser.claim(original);
            var base = new CoverageRules().assess(policy, claim);
            if (c.matches(base)) baseline++;
            if (live == null) System.out.println("PREVIEW " + c.name() + " L5 " + c.line());
            var sent = List.of(new Passage(5, c.line()));
            var observed = new java.util.ArrayList<Finding>();
            ClaimReviewer checked = passages -> {
                require(passages.equals(sent) && attempted.size() < 6 && attempted.add(c.name()));
                if (live != null) System.out.println("ATTEMPT " + attempted.size() + "/6 " + c.name());
                var findings = live == null ? c.expected() : live.extract(passages);
                if (live != null) for (var f : findings) {
                    System.out.printf("PROPOSAL %s %s %s %s sourceMatch=%s%n", f.topic(), f.actor(), f.polarity(),
                            f.time(), sent.contains(new Passage(f.line(), f.quote())));
                }
                observed.addAll(findings);
                return findings;
            };
            var review = new ClaimReview(checked, Set.of(ClaimReview.digest(original.text())), Profile.NARRATIVE);
            try {
                var a = review.apply(original, policy, claim, base);
                require(attempted.contains(c.name()) && a.evidence().stream().anyMatch(e ->
                        e.documentId().equals(original.id()) && e.line() == 5 && e.quote().equals(c.line())));
                completed++;
                if (observed.equals(c.expected())) facts++;
                if (c.matches(a)) outcomes++;
                System.out.printf("%s %s %s -> %s %s facts=%s outcome=%s%n", mode,
                        c.name(), base.decision(), a.decision(), a.applicableExclusions(),
                        observed.equals(c.expected()), c.matches(a));
            } catch (ReviewFailure failure) {
                System.out.printf("STOP %s %s attempts=%d completed=%d facts=%d outcomes=%d. No retry.%n",
                        c.name(), failure.getMessage(), attempted.size(), completed, facts, outcomes);
                throw failure;
            }
        }
        System.out.printf("%s rules=%d/6 facts=%d/6 outcomes=%d/6 attempts=%d%n",
                mode, baseline, facts, outcomes, live == null ? 0 : attempted.size());
        require(completed == 6 && facts == 6 && outcomes == 6);
    }

    public static void main(String[] args) throws Exception {
        var options = List.of(args);
        require(options.isEmpty() || options.equals(List.of("--live"))
                || options.equals(List.of("--follow-up")) || options.equals(List.of("--follow-up", "--live")));
        boolean followUp = options.contains("--follow-up");
        var cases = followUp ? FOLLOW_UP : CASES;
        System.out.println(followUp ? "Narrative follow-up" : "Original narrative trial");
        run(cases, null);
        if (!options.contains("--live")) return;
        var console = System.console();
        require(console != null);
        console.printf("Up to six paid %s calls with the six preview lines, one per request.%n", MODEL);
        if (!"AUTHORIZE SIX".equals(console.readLine("If authorized to send these examples, type AUTHORIZE SIX: "))) return;
        char[] key = console.readPassword("Local Anthropic key (hidden): ");
        if (key == null || key.length == 0) return;
        ClaimReviewer provider;
        try {
            provider = new AnthropicReviewer(MODEL, new String(key), Profile.NARRATIVE);
        } finally {
            Arrays.fill(key, '\0');
        }
        run(cases, provider);
    }
}
