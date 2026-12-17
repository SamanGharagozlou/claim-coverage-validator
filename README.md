# Claim coverage validator

This Java 21 service assesses English motor collision reports against submitted policy terms. A deterministic parser extracts facts and original source lines. Java rules evaluate coverage, exclusions and the deductible. The examples below use invented documents.

## Run locally

Use JDK 21. The wrapper downloads Maven 3.10.3 and the project uses Spring Boot 4.2.0.

```sh
./mvnw --version
./mvnw -B clean verify
java -jar target/claim-coverage-validator-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1
```

Use synthetic documents only. The API has no authentication. A concurrent in-memory map stores the original text under a fresh opaque ID per upload, even for the same policy number. **Restarting discards every document.** The application sets no limit on stored document count or total retained text and never evicts uploads. Repeated or large uploads can exhaust the JVM heap.

## Change one policy term

From another terminal at the project root, run these commands with curl and jq. The [claim](examples/claim.txt) reports the policyholder's BAC as 0.80. Only the threshold in the [policy](examples/policy.txt) changes.

```sh
base=http://127.0.0.1:8080
send_json() {
  curl -fsS -H 'Content-Type: application/json' --data-binary @- "$base/$1"
}
claim=$(jq -Rs '{text:.}' examples/claim.txt | send_json claims | jq -r .claim_id)
first=$(jq -Rs '{text:.}' examples/policy.txt | send_json policies | jq -r .policy_id)
assess() {
  jq -n --arg p "$1" --arg c "$claim" '{policy_id:$p,claim_id:$c}' | send_json validate | jq .
}
assess "$first"
second=$(sed 's/0\.60/0.80/' examples/policy.txt | jq -Rs '{text:.}' | send_json policies | jq -r .policy_id)
assess "$second"
assess "$first"
```

| Policy test | HTTP 200 decision | Article 9.4 | Deductible | Captured response |
|---|---|---|---|---|
| `0.80 > 0.60` | `NOT_COVERED` | Applied | `null` | [Full JSON](examples/not-covered.json) |
| `0.80 > 0.80` | `COVERED` | Does not apply | EUR 300.00 | [Full JSON](examples/covered.json) |

Both identify Article 7.1. The third request reproduces the first response. Generated IDs vary between runs.

## JSON contract

| POST path | Request | Success example |
|---|---|---|
| `/policies` | `{"text":"..."}` | 201 `{"policy_id":"6264fba1-bf1a-4c76-a742-d6a715352cab"}` |
| `/claims` | `{"text":"..."}` | 201 `{"claim_id":"bd9d2155-61fc-45c1-aa36-86509a98f687"}` |
| `/validate` | `{"policy_id":"...","claim_id":"..."}` | 200 with all fields below |

| Field | Type and meaning |
|---|---|
| `decision` | String enum `COVERED`, `NOT_COVERED`, `UNCERTAIN` or `PARTIAL`. `PARTIAL` requires two separately resolved loss components. |
| `applicable_coverage` | Grant clause string, even when excluded, or null if unidentified. |
| `applicable_exclusions` | Array of objects with string `clause` and `status` (`APPLIED` or `UNRESOLVED`). Empty if none apply or remain unresolved. |
| `deductible` | Object with decimal `amount` and string `currency` (EUR), or null when inapplicable or unresolved. Money and BAC comparisons use BigDecimal. |
| `evidence` | Array of objects with string `document_id`, `source_type` (POLICY or CLAIM), `field` (label or clause), verbatim `quote` and one-based integer `line`. |
| `confidence` | Ordinal string. HIGH means the rules reached a decision under the exercise assumptions below. LOW signals a material question for review. |
| `notes` | String explaining the decision or what to verify. |
| `requires_review` | Boolean, true for unresolved cases. |

Malformed JSON, missing request fields and blank strings (including Unicode whitespace) return 400. Unknown or wrong-kind upload IDs return 404. Two valid but different policy numbers in the documents return 422. Operational failures remain server errors.

You can upload incomplete nonblank documents. Each document needs one usable policy number for a definitive assessment. If either number is absent, invalid, repeated or ambiguous, validation returns HTTP 200 with `UNCERTAIN` and asks for review. Matching placeholders cannot establish that the policy applies to the claim.

## Try the motor examples

Use the shell functions from the first example. These requests reuse one policy with four claims.

```sh
motor=$(jq -Rs '{text:.}' examples/motor/policy.txt | send_json policies | jq -r .policy_id)
for report in queue bollard session mixed; do
  claim=$(jq -Rs '{text:.}' "examples/motor/$report.txt" | send_json claims | jq -r .claim_id)
  assess "$motor"
done
```

| Synthetic report | Decision under the [motor policy](examples/motor/policy.txt) | Deductible |
|---|---|---|
| [Ferry queue](examples/motor/queue.txt) | `COVERED` under Article 6.4. The special conditions waive the deductible. | EUR 0.00 |
| [Bollard](examples/motor/bollard.txt) | `NOT_COVERED` under Article 8.3. The two BAC mentions describe one observation above the limit. | null |
| [Track session](examples/motor/session.txt) | `UNCERTAIN`. Article 8.2 needs an event classification or controlling definition. | null |
| [Vehicle and belongings](examples/motor/mixed.txt) | `PARTIAL`. Article 6.4 covers the vehicle. Article 8.5 excludes the belongings. | EUR 375.50 on the vehicle only |

Try changing `Third party insured: Yes` to `No` or `Unknown`. An uninsured party defeats this waiver. Unknown insurance leaves the deductible open for review. In the bollard report, changing both measurements to the exact threshold clears the strict exclusion. Changing just one makes the evidence inconsistent.

For the track claim, keep its ID fixed and upload two independent versions of the original policy. Append `Article 10.1: All track sessions are excluded.` to one and `Article 10.2: Noncompetitive track sessions are permitted.` to the other. The first excludes this session and the second covers it. Replaying the original pair still returns `UNCERTAIN`.

## Supported text

Supply one policy and one incident per pair. Use the document bodies without assignment instructions, scenario labels or expected answers. This is a bounded English grammar. The examples and tests illustrate the supported phrases. Arbitrary paraphrases, multiple incidents, unrelated products and unlisted loss combinations need human interpretation.

- Put each reference, date field and EUR deductible on its own line. Common labels include `Policy number`, `Policy no.`, `Coverage period`, `Period of insurance`, `Incident date` and `Date of accident`. Use a colon. Dates accept ISO or English month names, including `29 February 2032` and `April 4, 2028`. Use `to`, `through` or a spaced dash between dates. Both endpoints are inclusive.
- Policy numbers may contain ASCII letters, digits, periods, underscores, slashes and hyphens. At least one letter or digit is required. The exact values `N/A` and `UNKNOWN` are placeholders in any letter case. Comparisons preserve leading zeros, punctuation and case.
- Use EUR or € before or after a nonnegative amount. Use at most two fractional digits. Grouped amounts with decimal fractions such as `1,025.25 EUR` and `€1.025,25` are supported. A single separator followed by three digits is ambiguous.
- Use numbered articles, bullets or the headings `Coverages`, `Exclusions` and `Special conditions`. Wrap clauses or narrative sentences across consecutive lines. Keep separate terms in separate items. The parser normalizes spacing and punctuation for recognition. Each cited physical line keeps its one-based position and exact original text.
- Identify the collision and damage to the insured vehicle through explicit fields or supported narrative wording. Names, addresses and administrative labels supply context. A third party's involvement alone never creates a liability claim. The supported mixed request is `Losses claimed: Insured vehicle and personal belongings` with an express belongings exclusion.
- A vehicle damage grant may list collision alongside other recognized risks in parentheses. A repair estimate naming a recognized vehicle part is taken to describe the insured loss in a single-loss report, unless it indicates a different owner or loss. The estimate does not determine the deductible or payout.
- The parser flags unrecognized policy terms for review and cites them. It recognizes selected facts within narratives and cannot guarantee detection of every qualification in free prose. Use only the documented patterns for decisions and check the quotes. Evidence can include contextual and opposing observations. Only exclusions marked `APPLIED` establish an exclusion.

## Decision conventions

The controller looks up immutable uploads and distinguishes input errors from coverage review. The rules require a usable pair, period, date, grant, standard deductible and evidence for the requested vehicle loss. A date outside the policy period defeats coverage. An established claim-wide exclusion overrides the grant and any component split. An unresolved exclusion without another decisive ground requires review. A deductible by itself cannot produce `PARTIAL`.

- **Intent and vehicle use.** Supported clauses concern intentional damage by the policyholder and commercial use without a written endorsement. Paid deliveries are an example of commercial use. An affirmative prior written endorsement clears that exception. A pending request or silence about permission leaves the matter unresolved when commercial use is established.
- **Delivery evidence.** The parser recognizes direct statements such as `I delivered parcels for pay` and `I made a paid delivery`. A denial concerns that activity alone. The other driver's work, an unrelated payment or a missing endorsement alone cannot establish commercial use. Conflicting accounts of paid deliveries and unresolved payment for delivery work can require review. Keep each actor and activity together. The parser does not resolve arbitrary pronouns or infer payment from a job title.
- **Events.** Competition or time and speed trials can trigger an exclusion. A circuit location alone does not establish racing. If the clause requires a closed venue, the rules also check for evidence that the venue was closed. Under this exercise's convention, even untimed, recreational use needs classification under a general competitive-event clause. An express track-session rule can resolve that question.
- **Alcohol and controlled substances.** Evaluate the supplied operator and threshold with `BigDecimal`. A negative report is distinct from silence. In the absence of an indicator, the engine does not presume impairment or require a police report. A material but unresolved reading requires review. Neither state creates an artificial BAC of zero. Evidence of drug impairment can independently trigger a combined clause.
- **Attribution.** A first-person driving account is taken as the policyholder's account. A bare police summary can corroborate an attributed driver measurement for the same incident if there is no competing subject. Equal decimals at different precision retain every citation. Conflicting readings, distinct stated times, unclear subjects or incompatible units require review. Use the same BAC scale throughout. An omitted unit assumes the common scale. There is no unit conversion. Third-party measurements cannot substitute for the driver's measurement.
- **Inferred driver.** In a single-vehicle incident, the rules can infer that the tested policyholder drove if a separate summary corroborates that reading and there is no evidence of another driver or third party. The response discloses the inference. A passenger statement or conflicting account requires review. This exercise assumption can affect a denial. Verify the driver's identity independently before relying on such a result.
- **Deductible.** Only after coverage is established do the rules check the waiver conditions in the policy. For the ferry example, a stationary vehicle hit from behind plus the other driver's admission supports a no-fault inference. This is an exercise assumption. The other party must also be identified and insured under that waiver. An established failed condition retains the standard amount. If only waiver facts are unresolved, the coverage decision stands with `deductible: null`, `confidence: LOW` and `requires_review: true`. A confirmed waiver returns EUR 0.00. An excluded or unresolved claim has no payable deductible.

### Third-party insurance at the incident

For waivers requiring insurance, an unqualified affirmative report is taken to describe the incident. A former insurer or expired policy alone leaves replacement coverage open. Explicit absence of current insurance retains the standard deductible. A policy active at impact can qualify even if it expired later, as can an active replacement. Unknown validity keeps an otherwise covered loss covered and sends the deductible for review. A waiver without an insurance prerequisite does not need this evidence.

Keep the timing and replacement details together in the third-party field or the same narrative sentence. Use relative timing such as `before the collision` or `active at impact`. The service does not check insurer records or reconstruct a sequence of policies from separate dates.

## Optional private check

After `./mvnw -B clean verify`, run the following from the project root on macOS or Linux. Set the four variables to explicit UTF-8 body files outside the checkout. Use a semicolon between classpath entries on Windows.

```sh
java -cp target/classes:target/test-classes \
  io.github.samangharagozlou.claimcoverage.LocalSampleCheck \
  "$POLICY_FILE" "$FIRST_REPORT" "$SECOND_REPORT" "$THIRD_REPORT"
```

This opt-in program runs the parser and rules in process, checks citation source IDs, lines and quotes, and prints decision summaries. It does not start a server, print raw text or persist reports. Compare the summaries with the intended outcomes yourself. It does not run as a CI test. Only invented documents are included in this repository.
