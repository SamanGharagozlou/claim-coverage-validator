# REST API and local operation

[Back to the README](../README.md)

Start the service using the [Docker](../README.md#run-the-demo) or [Java](../README.md#run-with-java-and-verify) instructions. Run the shell examples from the repository root in one terminal session. They use curl and jq. Keep review disabled for these synthetic examples.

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
| `confidence` | Ordinal string. HIGH means the rules reached a decision under the [documented assumptions](decisions.md). LOW signals a material question for review. |
| `notes` | String explaining the decision or what to verify. |
| `requires_review` | Boolean, true for unresolved cases. |

Malformed JSON, missing request fields and blank strings (including Unicode whitespace) return 400. Unknown or wrong-kind upload IDs return 404. Two valid but different policy numbers in the documents return 422. See [size and storage errors](#limits-and-failure-behavior) and [optional review failures](claim-review.md#data-flow-and-limits) for separate error paths.

You can upload incomplete nonblank documents. Each document needs one usable policy number for a definitive assessment. If either number is absent, invalid, repeated or ambiguous, validation returns HTTP 200 with `UNCERTAIN` and asks for review. Matching placeholders cannot establish that the policy applies to the claim.

## Change one policy term

The [claim](../examples/claim.txt) reports the policyholder's blood alcohol concentration (BAC) as 0.80. Only the threshold in the [policy](../examples/policy.txt) changes.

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
| `0.80 > 0.60` | `NOT_COVERED` | Applied | `null` | [Full JSON](../examples/not-covered.json) |
| `0.80 > 0.80` | `COVERED` | Does not apply | EUR 300.00 | [Full JSON](../examples/covered.json) |

Both identify Article 7.1. The third request reproduces the first response. Generated IDs vary between runs.

## Try the motor examples

Use the shell functions from [Change one policy term](#change-one-policy-term). These requests reuse one policy with four claims.

```sh
motor=$(jq -Rs '{text:.}' examples/motor/policy.txt | send_json policies | jq -r .policy_id)
for report in queue bollard session mixed; do
  claim=$(jq -Rs '{text:.}' "examples/motor/$report.txt" | send_json claims | jq -r .claim_id)
  assess "$motor"
done
```

| Synthetic report | Decision under the [motor policy](../examples/motor/policy.txt) | Deductible |
|---|---|---|
| [Ferry queue](../examples/motor/queue.txt) | `COVERED` under Article 6.4. The special conditions waive the deductible. | EUR 0.00 |
| [Bollard](../examples/motor/bollard.txt) | `NOT_COVERED` under Article 8.3. The two BAC mentions describe one observation above the limit. | null |
| [Track session](../examples/motor/session.txt) | `UNCERTAIN`. Article 8.2 needs an event classification or controlling definition. | null |
| [Vehicle and belongings](../examples/motor/mixed.txt) | `PARTIAL`. Article 6.4 covers the vehicle. Article 8.5 excludes the belongings. | EUR 375.50 on the vehicle only |

Try changing `Third party insured: Yes` to `No` or `Unknown`. An uninsured party defeats this waiver. Unknown insurance leaves the deductible open for review. In the bollard report, changing both measurements to the exact threshold clears the strict exclusion. Changing just one makes the evidence inconsistent.

For the track claim, keep its ID fixed and upload two independent versions of the original policy. Append `Article 10.1: All track sessions are excluded.` to one and `Article 10.2: Noncompetitive track sessions are permitted.` to the other. The first excludes this session and the second covers it. Replaying the original pair still returns `UNCERTAIN`.

## Review the evidence

With the default service running, open
[the local viewer](http://127.0.0.1:8080/review.html). No frontend build or credentials are needed.
The page submits both texts to the same three REST endpoints only when you select **Assess coverage**.
Use synthetic inputs. The page has no control over provider settings on a separately configured server.

1. Choose **Ferry queue collision** and assess. Select **Special conditions** directly in the decision rationale to inspect the two original policy lines behind the waiver.
2. Select **Claim**, then **Edit**. Change `Third party insured: Yes` to `Third party insured: Unknown`. Click **Done**, reassess and select **Compare with previous result**. The comparison shows the edited line beside both results. Coverage stays in place while the deductible changes from €0.00 to unresolved and requires review.
3. Choose **Recreational track day** and assess. Inspect Article 8.2 and the claim facts together. A citation can provide context. The decision and exclusion statuses say how the rules used it.

Java makes the decision. The viewer checks each citation's document ID, source, line number and exact quote before showing a result. It cannot verify the interpretation of a quote. Editing hides the current result. The previous successful assessment is available for comparison after reassessment. Changing examples clears that history. Each run creates new in-memory uploads that remain on the server until restart.

## Running in Docker

To check the container, run `python3 -B evaluation/check_container.py` with Python 3.10+ and the default limits. It waits for the viewer, checks an oversized upload, then runs the 12 development cases and a blank-input check. The checks use synthetic documents and consume upload capacity. Stop the service and clear its in-memory data with `docker compose down`.

The image runs as a non-root user. Compose maps port 8080 to host loopback, uses a read-only root filesystem and provides temporary space under /tmp. Inside the container the service listens on all interfaces so port forwarding works. Containers on the same network can reach it. Model review is off. Use the [native loopback setup](../README.md#run-with-java-and-verify) for [optional review](claim-review.md).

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
