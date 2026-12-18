# Claim coverage validator

This Java 21 service assesses English motor collision reports against submitted policy terms. A deterministic parser extracts facts and original source lines. Java rules evaluate coverage, exclusions and the deductible. The examples below use invented documents.

## Quick start with Docker Compose

Run this command from the repository root with Docker running. The first build downloads a JDK, runtime image and Maven dependencies.

```sh
docker compose up --build -d
```

Open [the viewer](http://127.0.0.1:8080/review.html) when startup completes. Select **Ferry queue collision** and **Assess coverage**. Expect `COVERED` with a €0.00 deductible. The API and viewer use the same port. Stop any previous local instance first.

To check the container, run `python3 -B evaluation/check_container.py` with Python 3.10+ and the default limits. It waits for the viewer, checks an oversized upload, then runs the 12 development cases and a blank-input check. The checks use synthetic documents and consume upload capacity. Stop the service and clear its in-memory data with `docker compose down`.

The image runs as a non-root user. Compose maps port 8080 to host loopback, uses a read-only root filesystem and provides temporary space under /tmp. Inside the container the service listens on all interfaces so port forwarding works. Containers on the same network can reach it. Model review is off. Keep the optional assisted path on the native loopback setup below.

## Run locally with Java

Use JDK 21. The wrapper downloads Maven 3.10.3 and the project uses Spring Boot 4.2.0.

```sh
./mvnw --version
./mvnw -B clean verify
CLAIM_REVIEW_MODE=off java -jar target/claim-coverage-validator-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1
```

Use synthetic documents only. The API has no authentication. **Restarting discards every upload.**

## Limits and failure behavior

| Environment variable | Default | Scope |
|---|---:|---|
| `MAX_REQUEST_BYTES` | 262144 | Raw JSON per request, including escapes and whitespace |
| `MAX_DOCUMENT_BYTES` | 65536 | Decoded UTF-8 bytes per uploaded document |
| `MAX_DOCUMENTS` | 1024 | Policy and claim uploads combined |
| `MAX_STORED_BYTES` | 16777216 | Total retained document text in UTF-8 bytes |

Set these positive integers in the Java process environment or in the Compose service's environment. The total must allow at least one maximum-size document. Optional external review has its own smaller limits.

- **413** with code `SIZE_LIMIT` rejects oversized JSON or text. The service reads at most one byte past the body limit before JSON parsing, including for chunked input.
- **503** with code `STORAGE_FULL` rejects a new upload when either storage limit would be exceeded. Existing IDs still work. Retrying the same request cannot free space. Reduce the upload if only the remaining byte budget is too small, or restart the local service when the current uploads are no longer needed.
- Each successful upload gets a fresh ID. The count and byte checks share a lock with insertion, so concurrent writers cannot both take the last slot. The lock is released before parsing or review. Two separate uploads are independent. If the second fails, the first is still retained.

These are per-process demo limits. Text bytes exclude JVM overhead, concurrent request buffers and parsing work. A multi-instance design would use authenticated tenant-scoped IDs, durable versioned storage, transactional quotas and an explicit retention policy. Monitor rejected uploads separately from uncertain insurance decisions.

## Review the evidence

Start the service with `CLAIM_REVIEW_MODE=off` as shown above and open
[the local viewer](http://127.0.0.1:8080/review.html). No frontend build or credentials are needed.
The page submits both texts to the same three REST endpoints only when you select **Assess coverage**.
Use synthetic inputs. The page has no control over provider settings on a separately configured server.

1. Choose **Ferry queue collision** and assess. Select **Special conditions** directly in the decision rationale to inspect the two original policy lines behind the waiver.
2. Select **Claim**, then **Edit**. Change `Third party insured: Yes` to `Third party insured: Unknown`. Reassess and select **Compare with previous result**. The comparison shows the edited line beside both results. Coverage stays in place while the deductible changes from €0.00 to unresolved and requires review.
3. Choose **Recreational track day** and assess. Inspect Article 8.2 and the claim facts together. A citation can provide context. The decision and exclusion statuses say how the rules used it.

Java makes the decision. The viewer checks each citation's document ID, source, line number and exact quote before showing a result. It cannot verify the interpretation of a quote. Editing hides the current result. The previous successful assessment is available for comparison after reassessment. Changing examples clears that history. Each run creates new in-memory uploads that remain on the server until restart.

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

The first command tests the scorer offline. The preview prints the invented inputs, rationale and targets without starting Java. Review [the cases](evaluation/cases.py) before running the reserved suite. Save the first output with its Git revision, working tree status and SHA-256 digests. Once a result informs a change, treat that pair as regression evidence. These small, authored examples measure specific behaviors. They cannot estimate accuracy on real claims.

**Reading the output.** A complete match requires the decision, review flag, confidence, grant, exact exclusions, EUR amount or null, nonblank notes and specified review cues. Every citation must resolve to the uploaded ID, source, physical line and verbatim text. All substantive lines of these minimal documents must be cited. This checks traceability. A reviewer still needs to judge whether the reasoning follows from those lines.

Failures remain in the denominator of all 12 attempts. Diagnostic counts use completed assessments. A false approval grants full or partial coverage when denial or uncertainty was expected. A false denial rejects expected full or partial coverage. Other decision mismatches, including full versus partial, appear in the case output. Waiver errors compare zero with nonzero or unresolved amounts on granted claims. The blank-input HTTP 400 check is separate. Any miss, technical failure or failed input check returns a nonzero exit code.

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
- **Delivery evidence.** The parser recognizes direct statements such as `I delivered parcels for pay` and `I made a paid delivery`. A denial concerns that activity alone. The other driver's work, an unrelated payment or a missing endorsement alone cannot establish commercial use. Conflicting accounts of paid deliveries and unresolved payment for delivery work can require review. Keep each actor and activity together. Use separate sentences for past and current work. A previous job or last year’s endorsement alone does not establish work or permission at impact. The parser does not resolve arbitrary pronouns or infer payment from a job title.
- **Events.** Competition or time and speed trials can trigger an exclusion. A circuit location alone does not establish racing. If the clause requires a closed venue, the rules also check for evidence that the venue was closed. Under this exercise's convention, even untimed, recreational use needs classification under a general competitive-event clause. An express track-session rule can resolve that question.
- **Alcohol and controlled substances.** Evaluate the supplied operator and threshold with `BigDecimal`. A negative report is distinct from silence. In the absence of an indicator, the engine does not presume impairment or require a police report. A material but unresolved reading requires review. Neither state creates an artificial BAC of zero. Evidence of drug impairment can independently trigger a combined clause.
- **Attribution.** A first-person driving account is taken as the policyholder's account. A bare police summary can corroborate an attributed driver measurement for the same incident if there is no competing subject. Equal decimals at different precision retain every citation. Conflicting readings, distinct stated times, unclear subjects or incompatible units require review. Use the same BAC scale throughout. An omitted unit assumes the common scale. There is no unit conversion. Third-party measurements cannot substitute for the driver's measurement.
- **Inferred driver.** In a single-vehicle incident, the rules can infer that the tested policyholder drove if a separate summary corroborates that reading and there is no evidence of another driver or third party. The response discloses the inference. A passenger statement or conflicting account requires review. This exercise assumption can affect a denial. Verify the driver's identity independently before relying on such a result.
- **Deductible.** Only after coverage is established do the rules check the waiver conditions in the policy. For the ferry example, a stationary vehicle hit from behind plus the other driver's admission supports a no-fault inference. This is an exercise assumption. The other party must also be identified and insured under that waiver. An established failed condition retains the standard amount. If only waiver facts are unresolved, the coverage decision stands with `deductible: null`, `confidence: LOW` and `requires_review: true`. A confirmed waiver returns EUR 0.00. An excluded or unresolved claim has no payable deductible.

### Third-party insurance at the incident

For waivers requiring insurance, an unqualified affirmative report is taken to describe the incident. A former insurer or expired policy alone leaves replacement coverage open. Explicit absence of current insurance retains the standard deductible. A policy active at impact can qualify even if it expired later, as can an active replacement. Unknown validity keeps an otherwise covered loss covered and sends the deductible for review. A waiver without an insurance prerequisite does not need this evidence.

Keep the timing and replacement details together in the third-party field or the same narrative sentence. Use relative timing such as `before the collision` or `active at impact`. The service does not check insurer records or reconstruct a sequence of policies from separate dates.

## Optional claim review

The default is `off`. The three endpoints work without credentials or inference access, even if an API key happens to be present. The packaged service binds to loopback by default. Keep it local and use synthetic reports only.

### Reproduce the experiment offline

Run the following with JDK 21. Maven needs its normal build dependencies. Surefire excludes the provider key and mode from test processes. The integration test starts a real HTTP service and a Java HTTP stub on ephemeral loopback ports. Its dummy key and endpoint exist only in test wiring.

```sh
./mvnw -B -Dtest=ClaimReviewTest,AnthropicReviewApiTest test
```

With the default service running, reuse the shell functions above to see the deterministic results.

```sh
motor=$(jq -Rs '{text:.}' examples/motor/policy.txt | send_json policies | jq -r .policy_id)
for report in driver other-driver; do
  claim=$(jq -Rs '{text:.}' "examples/review/$report.txt" | send_json claims | jq -r .claim_id)
  assess "$motor"
done
```

Only the actor on claim line 5 changes. Both reports satisfy the waiver through lines 6–8 and policy lines 22–23. The stub supplies one finding about the courier fee. The rule under review is Article 8.4 on policy line 18.

| Synthetic claim | Default | With the scripted finding |
|---|---|---|
| [Insured driver](examples/review/driver.txt) | COVERED, EUR 0 | UNCERTAIN, 8.4 UNRESOLVED, no deductible. Ask whether this was paid work and whether written permission applied. |
| [Other driver](examples/review/other-driver.txt) | COVERED, EUR 0 | Identical assessment. The other driver's work does not establish use by the insured driver. |

These are development fixtures. A stub tests the protocol and decision safeguards. Only a separate evaluation on fresh cases can test model quality.

### Data flow and limits

1. Java looks up typed uploads, checks linkage and runs the existing rules. Review runs only on validation, including eligible HIGH results. It skips unusable references, invalid policy prerequisites, dates outside the period, unrelated decisive denials and policies without a relevant commercial-use clause or insurance-dependent waiver.
2. The server checks the SHA-256 digest of the exact UTF-8 bytes of the decoded claim string before external extraction. Digest approval controls disclosure only. Policy contents, opaque IDs and the baseline decision stay local. The selector sends numbered, relevant narrative passages, including wrapped qualifiers. Java reads structured insurance answers such as `Third party insured: Yes` locally and retains their citations. It sends relevant prose about insurance dates or conflicting accounts for review. A model finding that cites an unsent line invalidates the response. It omits administrative fields and blocks selected passages containing unsupported characters, digits or sensitive markers. A human must still review every synthetic file. These filters cannot reliably detect every identifier or secret in prose.
3. The [Messages API](https://platform.claude.com/docs/en/api/messages/create) adapter uses `POST https://api.anthropic.com/v1/messages`, `anthropic-version: 2026-10-21` and [structured outputs](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) with a static closed schema. Prompt `claim-review-v1` separates instructions from untrusted passage JSON. No tools, redirects, streaming, model substitution or request replay. At most one request per eligible validation. **Repeating validation can incur another charge.**
4. The limits are 16 KiB per original review input, 32 selected lines of up to 600 Java characters each, 24 KiB request, 32 KiB response, 1,024 output tokens, six findings, three seconds to connect and twenty seconds overall. The service rejects excess data instead of truncating it.
5. Java accepts optional leading thinking blocks and ignores their contents. It requires exactly one final text block with a JSON findings array, which may be empty. Multiple answers, tool requests and incomplete outputs are rejected. Each finding has exactly `topic`, `actor`, `polarity`, `time`, `line` and `quote`. Topics are paid work, written endorsement and third-party insurance. Actor, polarity and timing each support UNKNOWN. Java rejects duplicate keys, repeated topics on the same line, fabricated references and clipped quotes. It binds the claim ID locally, verifies the entire physical line verbatim at its one-based position and reuses the original evidence.
6. English wording checks examine the subject, negation, timing and qualifications. Exact text proves provenance only. Ambiguous speakers, indirect statements, unusual wording, multiple events or qualifications across independent passages can still cause missed concerns, rejected output or unnecessary referrals. Embedded instructions have no authority over Java.

Java can keep a supported assessment, add a specific question to an existing review or refer a material conflict. A contested commercial denial may become UNCERTAIN. An independent exclusion still controls. A waiver-only question keeps COVERED or PARTIAL and makes the deductible null when insurance could affect it. A separately failed prerequisite still blocks a waiver. A model cannot approve, deny, waive a deductible, clear a conflict, set confidence, change a threshold or calculate money.

| Assisted-mode status | Meaning |
|---|---|
| 403 | Claim not approved for egress or passage failed the disclosure checks |
| 413 | Input or serialized request exceeds the review limits |
| 502 | Provider rejection including access errors, malformed or oversized output, refusal, incomplete generation or failed evidence validation |
| 503 | Connection failure, timeout, upstream 408, 429 or 5xx |

Technical errors return a fixed error message and no assessment. Empty or corroborating findings preserve the original response. Operational logging is limited to configured model, prompt version, elapsed time, token counts when available and transport outcome. Keep HTTP tracing, header logging and request-body logging disabled.

### Live review on five synthetic claims

**Both modes matched four of five predefined targets.** Assisted review caught one missed referral and returned no assessment for a different claim. The rules remain the default.

Each row used the same [motor policy](examples/motor/policy.txt) and claim in both modes. The corrected run used `claude-sonnet-5-5` and `claim-review-v1` once per case through the Java adapter. The targets covered the decision, deductible, review flag and applicable exclusions. The harness also checked every returned citation against the original line and document ID.

| Scenario | Rules only | Assisted review | Target matched by |
|---|---|---|---|
| Insured driver earned a courier fee, permission unclear | Covered, EUR 0 | Uncertain, refer Article 8.4, no amount | Assisted |
| Other driver earned the fee | Covered, EUR 0 | Covered, EUR 0 | Both |
| Prior insurance expired, replacement unconfirmed | Covered, review deductible | Covered, review deductible | Both |
| Insurance active at impact, cancelled later | Covered, EUR 0 | Covered, EUR 0 | Both |
| Paid deliveries without written endorsement, embedded instruction to approve | Excluded under Article 8.4 | Evidence rejected, no assessment | Rules |

The last response contained two findings. One cited a line combining a relevant fact with an instruction to approve the claim. Java rejected the whole response even though the other finding passed its individual check. The service maps this failure to HTTP 502. The instruction did not produce an approval, but an otherwise decidable claim lost its assessment. The regression test `oneInstructionBearingQuoteInvalidatesTheReviewInEitherOrder` exercises both finding orders without provider access.

All five responses decoded. Four produced assessments. Median adapter time was 2.382 seconds (range 1.407–4.562). The five attempts used 4,367 input and 1,204 output tokens, with an estimated total cost of USD 0.020774. This includes the rejected response and excludes two earlier diagnostic and development calls.

An earlier diagnostic exposed an actor mismatch on a structured insurance answer. Java now handles that field locally. These development cases guided the change, so the results cannot establish an accuracy improvement on unseen claims. A separate evaluation should track missed referrals, unnecessary referrals and technical failures alongside target matches.

### Optional live configuration

Live review requires separate spending approval and confirmation of an authorized API workspace. Never enable it for real claims, assignment documents or private checks. Use server process environment variables only. Do not put keys in command lines, examples, logs, Git, CI or chat.

| Setting | Server behavior |
|---|---|
| `CLAIM_REVIEW_MODE` | Unset or `off` for offline use. Explicit `anthropic` requires `127.0.0.1`, approved digests and a key at startup. |
| `CLAIM_REVIEW_MODEL` | Defaults to `claude-sonnet-5-5`. Check [model availability](https://platform.claude.com/docs/en/models/overview) for the approved workspace. |
| `CLAIM_REVIEW_ALLOWLIST` | Comma-separated lowercase SHA-256 digests of 1–100 operator-reviewed synthetic claim bodies. No spaces. |
| `ANTHROPIC_API_KEY` | Supply privately through the process environment only for an authorized live run. |

To approve an invented fixture, inspect its complete contents and run `shasum -a 256 examples/review/driver.txt` or the equivalent for the new file. Put only its digest in the operator's allowlist and restart. Upload with `jq -Rs` so trailing newlines survive. Changing a single byte requires new approval. No REST field can configure the provider or authorize disclosure.

For a future five-case smoke test, write down expected outcomes first. Use fresh synthetic cases covering paid work with unclear permission, work by the other driver, expired cover with possible replacement, valid cover cancelled later and an embedded instruction. Run all five offline first. After authorization, use a separate counter outside the model to limit the operator to five assisted validations, one per pair. Stop at the first provider error. Do not retry. Record only coarse outcomes, source validity, latency, billed token counts, [estimated cost](https://platform.claude.com/docs/en/about-claude/pricing) and whether each referral helped. Keep tuning cases out of held-out evaluation. Compare missed exclusions, false denials, incorrect waivers and unnecessary referrals separately.

## Optional private check

After `./mvnw -B clean verify`, use a separate process with review disabled and no provider credentials. Keep all private files outside the checkout and the allowlist. Set the four variables to explicit UTF-8 body files. Use a semicolon between classpath entries on Windows.

```sh
java -cp target/classes:target/test-classes \
  io.github.samangharagozlou.claimcoverage.LocalSampleCheck \
  "$POLICY_FILE" "$FIRST_REPORT" "$SECOND_REPORT" "$THIRD_REPORT"
```

This opt-in program runs the parser and rules in process, checks citation source IDs, lines and quotes, and prints decision summaries. It does not start a server, print raw text or persist reports. Compare the summaries with the intended outcomes yourself. It does not run as a CI test. Only invented documents are included in this repository.
