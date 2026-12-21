# Claim Coverage Validator

[![Verify on main](https://github.com/SamanGharagozlou/claim-coverage-validator/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/SamanGharagozlou/claim-coverage-validator/actions/workflows/verify.yml?query=branch%3Amain)

A collision can be covered even when the deductible is still in dispute. This Java 21 and Spring Boot service evaluates a motor policy and claim together, explains the decision and links each citation to the original text.

The REST API and browser viewer run locally without an API key. Use synthetic documents. The service has no authentication and clears all uploads on restart.

[API and examples](docs/api.md) · [Decision rules](docs/decisions.md) · [Evaluation](docs/evaluation.md) · [Optional AI review](docs/claim-review.md)

## Run the demo

Start Docker and make sure port 8080 is free. The first build downloads the Java images and Maven dependencies.

```sh
git clone https://github.com/SamanGharagozlou/claim-coverage-validator.git
cd claim-coverage-validator
docker compose up --build -d
```

Already cloned the repository? Run just the last command from its root. When startup finishes, open the [coverage viewer](http://127.0.0.1:8080/review.html).

1. Choose **Ferry queue collision** and click **Assess coverage**. Article 6.4 covers the damage. Click **Special conditions** to see why the deductible is €0.00.
2. Select **Claim** and **Edit**. Change `Third party insured: Yes` to `Third party insured: Unknown`. Click **Done**, assess again and select **Compare with previous result**.
3. The vehicle remains covered. The policy requires proof of third-party insurance for the waiver, so the amount is now unresolved. Close the comparison and select **View JSON**. Look for `"deductible": null` and `"requires_review": true`.

Try `No` instead. A confirmed uninsured third party defeats this waiver and the standard €375.50 deductible applies. Coverage stays the same in all three cases.

| Viewer example | Decision | What to inspect |
|---|---|---|
| [Ferry queue collision](examples/motor/queue.txt) | `COVERED` | Fault, identification and insurance each matter for the waiver. |
| [Bollard collision](examples/motor/bollard.txt) | `NOT_COVERED` | The driver's blood alcohol concentration (BAC) of 0.78‰ exceeds the 0.65‰ threshold in Article 8.3. |
| [Recreational track day](examples/motor/session.txt) | `UNCERTAIN` | Article 8.2 requires an event classification. The session was untimed. |
| [Vehicle and belongings](examples/motor/mixed.txt) | `PARTIAL` | Article 8.5 excludes belongings. The vehicle remains covered. |

All four use the [same policy](examples/motor/policy.txt). Stop the container and clear its uploads with `docker compose down`.

To test your own policy and three claims without committing the files, follow the [local sample check](docs/evaluation.md#optional-private-check).

## How an assessment works

The viewer uses the same [three POST requests](docs/api.md#json-contract) as any other client. Upload each text once, then submit the two returned IDs to validate that exact pair.

```mermaid
flowchart TD
    P["POST /policies"] --> S["In-memory document store"]
    C["POST /claims"] --> S
    V["POST /validate with both IDs"] -->|"Look up pair"| S
    S -->|"Original texts"| F["Parse terms, facts and source lines"]
    F --> R["Java rules evaluate each loss and deductible"]
    R -->|"Default"| A["Assessment with citations"]
    R -->|"Optional AI review"| Q["Validate findings from selected claim lines"]
    Q -->|"Keep result or flag for review"| A
    Q -->|"Invalid response"| E["Error without an assessment"]
```

### Design choices

- **Exact inputs.** The client already identifies both documents. Looking them up by ID avoids searching unrelated policies. The [bounded store](docs/api.md#limits-and-failure-behavior) supports replay until restart.
- **Traceable rules.** The [parser](src/main/java/io/github/samangharagozlou/claimcoverage/DocumentParser.java) retains original lines. [CoverageRules](src/main/java/io/github/samangharagozlou/claimcoverage/CoverageRules.java) resolves coverage before [DeductibleRules](src/main/java/io/github/samangharagozlou/claimcoverage/DeductibleRules.java) checks the waiver. [Change one policy threshold](docs/api.md#change-one-policy-term) to see how a strict decimal comparison changes the outcome.
- **Uncertain evidence.** A driver admitting deliberate damage and a witness alleging the same conduct call for different decisions. The latter prompts review with a reference to the claim passage. [Focused regression tests](docs/evaluation.md#check-exclusion-evidence) cover this distinction and other changes in wording.
- **Optional AI.** Java decides coverage and calculates the deductible. In a [live follow-up on six synthetic claims](docs/claim-review.md#live-narrative-results), the model helped identify the relevant policy clause in two cases already flagged for review. All six coverage decisions stayed the same. In a [separate five-case trial](docs/claim-review.md#live-review-on-five-synthetic-claims), one response failed evidence validation. Both profiles are off by default.

## Assumptions and limits

The parser handles [specific English wording](docs/decisions.md#supported-text), one policy, one incident and EUR amounts. It treats a first-person driving account as the policyholder's account. In the ferry example, a stationary vehicle struck from behind and the other driver's admission support the no-fault inference.

An unfamiliar phrase can hide a qualification. Check each cited line for the actor, timing and negation. `HIGH` and `LOW` are rule-based confidence labels without probability estimates. A missing fact can produce HTTP 200 with a review question. A mismatched pair of valid policy numbers produces HTTP 422.

## Run with Java and verify

For a native run, use JDK 21 from the repository root with port 8080 free. The wrapper downloads Maven.

```sh
./mvnw -B clean verify
CLAIM_REVIEW_MODE=off java -jar target/claim-coverage-validator-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1
```

Python 3.10+ is optional. Run these checks from the repository root on macOS or Linux.

| Command | What it verifies |
|---|---|
| `python3 -B evaluation/test_run.py` | The evaluation scorer, offline |
| `python3 -B evaluation/run.py` | A clean Maven build and 12 development scenarios on a temporary server |
| `python3 -B evaluation/run.py --suite reserved` | A separate 12-case regression suite on a temporary server |
| `python3 -B evaluation/check_container.py` | The running Compose service, viewer, input limits and development scenarios |

[The build for `f9dceae`](https://github.com/SamanGharagozlou/claim-coverage-validator/actions/runs/50463498655) passed all 484 Java tests and 9 Python tests. All 12 container scenarios matched their expected outcomes. The container scenarios reuse the development suite. These [regression checks](docs/evaluation.md) cannot establish real-world accuracy.
