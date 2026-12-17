# Claim coverage validator

An evidence-based insurance claim coverage validation service. This first version assesses one synthetic motor collision using deterministic rules. Each assessment links its conclusion to the submitted policy and claim. AI document understanding is future work.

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
| `decision` | String enum `COVERED`, `NOT_COVERED`, `UNCERTAIN` or `PARTIAL`. Mixed-item partial decisions are reserved for later. |
| `applicable_coverage` | Grant clause string, even when excluded, or null if unidentified. |
| `applicable_exclusions` | Array of objects with string `clause` and `status` (`APPLIED` or `UNRESOLVED`). Empty if none apply or remain unresolved. |
| `deductible` | Object with decimal `amount` and string `currency` (EUR), or null when inapplicable or unresolved. Money and BAC comparisons use BigDecimal. |
| `evidence` | Array of objects with string `document_id`, `source_type` (POLICY or CLAIM), `field` (label or clause), verbatim `quote` and one-based integer `line`. |
| `confidence` | Ordinal string. HIGH requires complete decisive evidence. LOW signals material uncertainty. |
| `notes` | String explaining the decision or what to verify. |
| `requires_review` | Boolean, true for unresolved cases. |

Malformed JSON, missing request fields and blank strings (including Unicode whitespace) return 400. Unknown or wrong-kind upload IDs return 404. Two valid but different policy numbers in the documents return 422. Operational failures remain server errors.

You can upload incomplete nonblank documents. Each document needs one usable policy number for a definitive assessment. If either number is absent, invalid, repeated or ambiguous, validation returns HTTP 200 with `UNCERTAIN` and asks for review. Matching placeholders cannot establish that the policy applies to the claim.

## Supported text

Follow the example wording, one field or article per line. Order, horizontal spacing, label case, article numbers, policy references, ISO dates, EUR amounts and BAC values can vary. Use decimal points, up to two fractional digits for EUR, and the same BAC scale in both documents.

Policy numbers may contain ASCII letters, digits, periods, underscores, slashes and hyphens. At least one letter or digit is required. The exact values `N/A` and `UNKNOWN` are placeholders in any letter case. Valid numbers such as `007`, `UNKNOWN-1` and `AB/12.3` retain their leading zeros, punctuation and case when compared.

The parser matches complete lines and preserves the originals for citations. The rules require a collision grant, a collision involving damage to the insured vehicle, the policyholder as driver, one policyholder BAC measurement, a deductible and the stated exclusion with `>` or `>=`. The rules check both period boundaries inclusively before applying the exclusion.

Missing, duplicate or contradictory evidence material to the decision produces HTTP 200 with `UNCERTAIN` and review notes. Third-party BAC readings are cited for context. Even conflicting third-party readings cannot replace or override a policyholder measurement. Unsupported terms, including waiver clauses and track-day exceptions, also require review. Free-form documents and mixed-item claims are outside this baseline.
