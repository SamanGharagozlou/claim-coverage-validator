# Optional AI claim review

[Back to the README](../README.md)

The default is `off`. The external model extracts candidate evidence. Java decides whether a finding warrants review. See the [five-case results](#live-review-on-five-synthetic-claims) for one useful referral and one rejected response.

The three endpoints work without credentials or inference access, even if an API key happens to be present. The packaged service binds to loopback by default. Keep it local and use synthetic reports only.

## Reproduce the experiment offline

Run the following from the repository root with JDK 21. Maven needs its normal build dependencies. Surefire excludes the provider key and mode from test processes. The integration test starts a real HTTP service and a Java HTTP stub on ephemeral loopback ports. Its dummy key and endpoint exist only in test wiring.

```sh
./mvnw -B -Dtest=ClaimReviewTest,AnthropicReviewApiTest test
```

With the default service running, run the [policy threshold example](api.md#change-one-policy-term) and reuse its shell functions in the same terminal to see the deterministic results.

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
| [Insured driver](../examples/review/driver.txt) | COVERED, EUR 0 | UNCERTAIN, 8.4 UNRESOLVED, no deductible. Ask whether this was paid work and whether written permission applied. |
| [Other driver](../examples/review/other-driver.txt) | COVERED, EUR 0 | Identical assessment. The other driver's work does not establish use by the insured driver. |

These are development fixtures. A stub tests the protocol and decision safeguards. Only a separate evaluation on fresh cases can test model quality.

## Data flow and limits

1. Java looks up typed uploads, checks linkage and runs the existing rules. Review runs only on validation, including eligible HIGH results. It skips unusable references, invalid policy prerequisites, dates outside the period, unrelated decisive denials and policies without a relevant commercial-use clause or insurance-dependent waiver.
2. The server checks the SHA-256 digest of the exact UTF-8 bytes of the decoded claim string before external extraction. Digest approval controls disclosure only. Policy contents, opaque IDs and the baseline decision stay local. The selector sends numbered, relevant narrative passages, including wrapped qualifiers. Java reads structured insurance answers such as `Third party insured: Yes` locally and retains their citations. It sends relevant prose about insurance dates or conflicting accounts for review. A model finding that cites an unsent line invalidates the response. It omits administrative fields and blocks selected passages containing unsupported characters, digits or sensitive markers. A human must still review every synthetic file. These filters cannot reliably detect every identifier or secret in prose.
3. The [Messages API](https://platform.claude.com/docs/en/api/messages/create) adapter uses `POST https://api.anthropic.com/v1/messages`, `anthropic-version: 2026-10-21` and [structured outputs](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) with a static closed schema. Prompt `claim-review-v1` separates instructions from untrusted passage JSON. No tools, redirects, streaming, model substitution or request replay. At most one request per eligible validation. **Repeating validation can incur another charge.**
4. The limits are 16 KiB per original review input, 32 selected lines of up to 600 Java characters each, 24 KiB request, 32 KiB response, 1,024 output tokens, six findings, three seconds to connect and twenty seconds overall. The service rejects excess data instead of truncating it.
5. Java accepts optional leading thinking blocks and ignores their contents. It requires exactly one final text block with a JSON findings array, which may be empty. Multiple answers, tool requests and incomplete outputs are rejected. Each finding has exactly `topic`, `actor`, `polarity`, `time`, `line` and `quote`. Topics are paid work, written endorsement and third-party insurance. Actor, polarity and timing each support UNKNOWN. Java rejects duplicate keys, repeated topics on the same line, fabricated references and clipped quotes. It binds the claim ID locally, verifies the entire physical line verbatim at its one-based position and reuses the original evidence.
6. English wording checks examine the subject, negation, timing and qualifications. Exact text proves provenance only. Ambiguous speakers, indirect statements, unusual wording, multiple events or qualifications across independent passages can still cause missed concerns, rejected output or unnecessary referrals. Embedded instructions have no authority over Java.

For example, the selector passes a statement about driving passengers for money to the reviewer when the report is eligible and approved. The validator also recognizes that wording in a full-line paid-work finding. The rule engine can already decide this case when it has clear evidence about permission. A separate scripted test exercises an additional referral for carrying parcels in exchange for money. The tests check routing, verification and referral behavior. They do not measure how often a live provider would extract the right facts.

Java can keep a supported assessment, add a specific question to an existing review or refer a material conflict. A contested commercial denial may become UNCERTAIN. An independent exclusion still controls. A waiver-only question keeps COVERED or PARTIAL and makes the deductible null when insurance could affect it. A separately failed prerequisite still blocks a waiver. A model cannot approve, deny, waive a deductible, clear a conflict, set confidence, change a threshold or calculate money.

| Assisted-mode status | Meaning |
|---|---|
| 403 | Claim not approved for egress or passage failed the disclosure checks |
| 413 | Input or serialized request exceeds the review limits |
| 502 | Provider rejection including access errors, malformed or oversized output, refusal, incomplete generation or failed evidence validation |
| 503 | Connection failure, timeout, upstream 408, 429 or 5xx |

Technical errors return a fixed error message and no assessment. Empty or corroborating findings preserve the original response. Operational logging is limited to configured model, prompt version, elapsed time, token counts when available and transport outcome. Keep HTTP tracing, header logging and request-body logging disabled.

## Live review on five synthetic claims

**Both modes matched four of five predefined targets.** Assisted review caught one missed referral and returned no assessment for a different claim. The rules remain the default.

Each row used the same [motor policy](../examples/motor/policy.txt) and claim in both modes. The corrected run used `claude-sonnet-5-5` and `claim-review-v1` once per case through the Java adapter. The targets covered the decision, deductible, review flag and applicable exclusions. The harness also checked every returned citation against the original line and document ID.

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

## Optional live configuration

Live review requires separate spending approval and confirmation of an authorized API workspace. Never enable it for real claims, confidential documents or private checks. Use server process environment variables only. Do not put keys in command lines, examples, logs, Git, CI or chat.

| Setting | Server behavior |
|---|---|
| `CLAIM_REVIEW_MODE` | Unset or `off` for offline use. Explicit `anthropic` requires `127.0.0.1`, approved digests and a key at startup. |
| `CLAIM_REVIEW_MODEL` | Defaults to `claude-sonnet-5-5`. Check [model availability](https://platform.claude.com/docs/en/models/overview) for the approved workspace. |
| `CLAIM_REVIEW_ALLOWLIST` | Comma-separated lowercase SHA-256 digests of 1–100 operator-reviewed synthetic claim bodies. No spaces. |
| `ANTHROPIC_API_KEY` | Supply privately through the process environment only for an authorized live run. |

To approve an invented fixture, inspect its complete contents and run `shasum -a 256 examples/review/driver.txt` or the equivalent for the new file. Put only its digest in the operator's allowlist and restart. Upload with `jq -Rs` so trailing newlines survive. Changing a single byte requires new approval. No REST field can configure the provider or authorize disclosure.

For a future five-case smoke test, write down expected outcomes first. Use fresh synthetic cases covering paid work with unclear permission, work by the other driver, expired cover with possible replacement, valid cover cancelled later and an embedded instruction. Run all five offline first. After authorization, use a separate counter outside the model to limit the operator to five assisted validations, one per pair. Stop at the first provider error. Do not retry. Record only coarse outcomes, source validity, latency, billed token counts, [estimated cost](https://platform.claude.com/docs/en/about-claude/pricing) and whether each referral helped. Keep tuning cases out of held-out evaluation. Compare missed exclusions, false denials, incorrect waivers and unnecessary referrals separately.
