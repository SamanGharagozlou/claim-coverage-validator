# Testing and evaluation

[Back to the README](../README.md)

Run commands from the repository root. The [verification workflow](../.github/workflows/verify.yml) runs Java tests, Python scorer tests and the container check. The reserved suite runs separately.

## Check the build

```sh
./mvnw -B clean verify
python3 -B evaluation/test_run.py
```

Use JDK 21 and Python 3.10 or later. Maven comes from the wrapper. The Java tests cover parsing, rules, API behavior, storage limits and offline provider integration. For a running Compose service, use the [container check](api.md#running-in-docker).

## Check exclusion evidence

Run the focused checks with `./mvnw -B -Dtest=MotorRulesTest,MotorApiTest,ClaimReviewTest test`. They compare the same paid activity with permission present, absent and unknown. They also check direct admissions against reported allegations, passengers against drivers, and unrelated payments against fares. The API tests verify original line numbers and quotes, including a wrapped allegation. The reviewer tests use scripted findings to check that relevant evidence reaches the validator and that unsupported findings cannot set a decision.

Run `./mvnw -B -Dtest=StatementEvidenceTest,NarrativeReviewTest test` to check the effect of adding a weather sentence, moving a line break or changing who acted. The tests check exact source quotes, unresolved exclusions and the treatment of insurance details. They also challenge the reviewer with incorrect actors and timing. These are development regressions using local inputs and scripted findings.

When evaluating new wording, count missed referrals, unnecessary referrals and unsupported denials separately. Check the coverage decision, the exclusion and its status, the review flag and the exact amount. A correct quote alone cannot tell you whether the service interpreted it correctly. Keep cases used during development separate from an independent evaluation.

## Evaluate paired claims

With JDK 21, Git and Python 3.10+ on macOS or Linux, run from the project root.

```sh
python3 -B evaluation/run.py
```

This optional standard-library client runs a clean Maven verification, starts a temporary copy of the packaged service on a random loopback port and stops it on exit. It disables model review and removes the provider key from child processes. Maven may download dependencies. The Java service runs independently of Python.

The default development suite sends 12 synthetic assessments through all three endpoints. Each pair changes one fact. For example, at 0.55‰ a strict limit of `> 0.55‰` allows coverage while `>= 0.55‰` excludes it. In another pair, both reports are covered, but unknown insurance leaves the deductible open for review and explicit lack of insurance retains EUR 247.35.

| Suite | Paired changes |
|---|---|
| Development | Threshold operator, period end, insurance status, belongings, missing date, driver performing paid work |
| Reserved | Endorsement, identification, timing of cancellation or expiry, track permission, irrelevant file code, impairment negation |

```sh
python3 -B evaluation/test_run.py
python3 -B evaluation/run.py --suite reserved --preview
python3 -B evaluation/run.py --suite reserved
```

The first command tests the scorer offline. The preview prints the invented inputs, rationale and targets without starting Java. Both [sets of cases](../evaluation/cases.py) are published and have been run. Treat them as regression checks. For a future holdout, fix the labels before the first run and save the Git revision, working tree status and fixture digests with the results. These small, authored examples measure specific behaviors. They cannot estimate accuracy on real claims.

**Reading the output.** A complete match requires the decision, review flag, confidence, grant, exact exclusions, EUR amount or null, nonblank notes and specified review cues. Every citation must resolve to the uploaded ID, source, physical line and verbatim text. All substantive lines of these minimal documents must be cited. This checks traceability. A reviewer still needs to judge whether the reasoning follows from those lines.

Failures remain in the denominator of all 12 attempts. Diagnostic counts use completed assessments. A false approval grants full or partial coverage when denial or uncertainty was expected. A false denial rejects expected full or partial coverage. Other decision mismatches, including full versus partial, appear in the case output. Waiver errors compare zero with nonzero or unresolved amounts on granted claims. The blank-input HTTP 400 check is separate. Any miss, technical failure or failed input check returns a nonzero exit code.

## Optional private check

After `./mvnw -B clean verify`, use a separate process with review disabled and no provider credentials. Keep all private files outside the checkout and the allowlist. Set the four variables to explicit UTF-8 body files. Use a semicolon between classpath entries on Windows.

```sh
java -cp target/classes:target/test-classes \
  io.github.samangharagozlou.claimcoverage.LocalSampleCheck \
  "$POLICY_FILE" "$FIRST_REPORT" "$SECOND_REPORT" "$THIRD_REPORT"
```

This opt-in program runs the parser and rules in process, checks citation source IDs, lines and quotes, and prints decision summaries. It does not start a server, print raw text or persist reports. Compare the summaries with the intended outcomes yourself. It does not run as a CI test. Only invented documents are included in this repository.
