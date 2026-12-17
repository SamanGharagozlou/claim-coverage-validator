package io.github.samangharagozlou.claimcoverage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.github.samangharagozlou.claimcoverage.Assessment.Source.*;
import static io.github.samangharagozlou.claimcoverage.DocumentStore.Document;

/** Opt-in, in-process verification. No HTTP, persistent storage, filenames, notes or source quotes in output. */
public final class LocalSampleCheck {
    public static void main(String[] args) {
        if (args.length != 4) {
            System.err.println("Supply the policy and three report bodies as four UTF-8 paths.");
            System.exit(2);
        }
        try {
            var parser = new DocumentParser();
            var rules = new CoverageRules();
            String original = Files.readString(Path.of(args[0]));
            var policy = parser.policy(new Document("policy", POLICY, original));
            for (int i = 1; i < args.length; i++) {
                String report = Files.readString(Path.of(args[i]));
                var claim = parser.claim(new Document("claim", CLAIM, report));
                if (CoverageRules.referencesConflict(policy, claim)) {
                    System.out.printf("Report %d: policy mismatch (422)%n", i);
                    continue;
                }
                var result = rules.assess(policy, claim);
                String[] policyLines = original.split("\\R");
                String[] claimLines = report.split("\\R");
                for (var citation : result.evidence()) {
                    boolean fromPolicy = citation.sourceType() == POLICY;
                    var text = fromPolicy ? policyLines : claimLines;
                    if (!citation.quote().equals(text[citation.line() - 1])
                            || !citation.documentId().equals(fromPolicy ? "policy" : "claim")) {
                        throw new IllegalStateException("Citation mismatch");
                    }
                }
                System.out.printf("Report %d: %s, deductible=%s, review=%s, verified citations=%d%n",
                        i, result.decision(), result.deductible() == null ? "null" : "EUR " + result.deductible().amount(),
                        result.requiresReview(), result.evidence().size());
            }
        } catch (IOException | RuntimeException error) {
            System.err.println("Local verification failed (" + error.getClass().getSimpleName() + ").");
            System.exit(1);
        }
    }
}
