# Optional AI claim review

[Back to the README](../README.md)

The default is `off`. The external model extracts candidate evidence. Java decides whether a finding warrants review. The [six-case narrative trial](#live-narrative-results) and [five-case commercial and insurance trial](#live-review-on-five-synthetic-claims) test different questions.

The three endpoints work without credentials or inference access, even if an API key happens to be present. The packaged service binds to loopback by default. Keep it local and use synthetic reports only.

Choose one profile at a time. The original `anthropic` profile checks paid work, written permission and third-party insurance. The [narrative experiment](#narrative-review) uses a separate prompt, schema and approval list for two different questions.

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

The following describes the original `anthropic` profile.

1. Java looks up typed uploads, checks linkage and runs the existing rules. Review runs only on validation, including eligible HIGH results. It skips unusable references, invalid policy prerequisites, dates outside the period, unrelated decisive denials and policies without a relevant commercial-use clause or insurance-dependent waiver.
2. The server checks the SHA-256 digest of the exact UTF-8 bytes of the decoded claim string before external extraction. Digest approval controls disclosure only. Policy contents, opaque IDs and the baseline decision stay local. The selector sends numbered, relevant narrative passages, including wrapped qualifiers. Java reads structured insurance answers such as `Third party insured: Yes` locally and retains their citations. It can send relevant prose about insurance dates or conflicting accounts for review. Passages classified locally as pending insurance, including recognized certificate and contact exchanges, stay local. A model finding that cites an unsent line invalidates the response. It omits administrative fields and blocks selected passages containing unsupported characters, digits or sensitive markers. A human must still review every synthetic file. These filters cannot reliably detect every identifier or secret in prose.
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

## Narrative review

“Against the clock” can imply competition even when the report never mentions a race. “I wanted to reach the exit” can appear next to a description of a wreck without implying intent to cause damage. The experiment asks who did what, at what time and with what qualification. The provider receives eligible prose without a competition or intent keyword filter. Java checks the response against the original lines before it considers a referral.

Run the [six fixed cases](../src/test/java/io/github/samangharagozlou/claimcoverage/NarrativeTrial.java) from the repository root with Java 21 and Python 3. No server, credentials or provider requests are needed.

```sh
./mvnw -B clean verify
python3 -B evaluation/narrative_trial.py
```

| What changes | Refer for review | Keep the original result |
|---|---|---|
| Actor | Insured driver trying for the fastest lap | Other driver doing so |
| Timing | Competing to reach the finish line at impact | Same activity last year |
| Intent | Driver wanted to wreck the car | Driver wanted to reach the exit and lost control |

The standard deductible is EUR 375.50 in the three controls. For a referral the target is UNCERTAIN, an unresolved policy clause, LOW confidence and no amount. The offline runner supplies the expected findings directly to check how Java handles each case.

### Current offline results

Run `python3 -B evaluation/narrative_trial.py --follow-up` for six additional synthetic cases. The original cases remain available with no flags. Both sets use the same policy, evidence checks and scoring.

| Six-case set | Rules alone | With scripted findings | What the findings add |
|---|---:|---:|---|
| Original | 5/6 | 6/6 | Identify the competition clause for the finish-line account |
| Follow-up | 4/6 | 6/6 | Identify competition in a duel and intentional damage in the account of aiming at a fence |

In each of the three mismatches, the rules already request review. The extra finding identifies the unresolved policy clause. A local rule now catches the driver's fastest-lap objective without a model call. The follow-up also checks attribution to another driver, an earlier event and an attempt to avoid damage.

The scripted run supplies the expected findings directly. It tests the Java response to those findings. Measuring extraction requires a separate live run. Both sets are small development examples.

### Live narrative results

#### Follow-up with the revised parser

On 21 December 2026, the adapter completed six requests using `claude-sonnet-5-5` and prompt `narrative-review-v1`. The [follow-up cases](../src/test/java/io/github/samangharagozlou/claimcoverage/NarrativeTrial.java) test three distinctions. Who was driving competitively? Was it happening at impact? Did the driver mean to cause damage?

**All six coverage decisions and review flags stayed the same.** The rules matched four of six full assessment targets. With live extraction, Java matched all six. The difference was the question a claims handler would see in two cases.

| Claim | Rules alone | With live extraction |
|---|---|---|
| Driver trying to beat a lap time | Review under Article 8.2 | Same |
| Other driver doing so | Covered, EUR 375.50 | Same |
| Drivers trying to outpace each other to the flag | Review, clause unidentified | Verify competition under Article 8.2 |
| Same activity a week earlier | Covered, EUR 375.50 | Same |
| Driver aiming at a fence to dent the door | Review, clause unidentified | Verify intent under Article 8.1 |
| Driver swerving to avoid the fence | Covered, EUR 375.50 | Same |

All three referrals stayed `UNCERTAIN` with no deductible amount. Java marked the relevant clauses `UNRESOLVED` for human review. Five responses contained one finding with an exact source quote. The avoidance case correctly returned an empty list. All six finding lists matched the expected topic, actor, polarity, timing and source where applicable.

The adapter reported 5,552 input tokens and 1,533 output tokens. Median adapter time was 4.097 seconds per request, ranging from 1.556 to 4.581 seconds. These figures describe one run on six selected synthetic examples. They do not measure performance on unseen claims or end-to-end HTTP latency.

#### Original trial with the earlier parser

The following run used the original six cases before the statement-level parser changes. See [0804df3](https://github.com/SamanGharagozlou/claim-coverage-validator/tree/0804df3fbb7f50f2757f563c97a2d552a20e98ff) for that revision. The two live runs used different cases and parser versions, so their scores should be reported separately.

On 21 December 2026, the Java adapter made one request per example using `claude-sonnet-5-5` and prompt `narrative-review-v1`. All six requests completed. Rules alone returned COVERED for every case. With live extraction, Java referred the three cases that needed a second look and left the three controls unchanged.

| Method | Exact finding lists | Matching assessment outcomes |
|---|---:|---:|
| Rules alone | No extraction | 3/6 |
| Scripted findings | Supplied by the test | 6/6 |
| Live extraction | 6/6 | 6/6 |

Five responses each contained one finding with an exact source quote. The sixth correctly returned an empty list. In that account the driver wanted to reach the exit and then lost control. The word “wanted” referred to the destination. The driver expressed no intent to cause damage.

Java flagged the two current competition accounts under Article 8.2 and the stated intent to wreck the car under Article 8.1. All three clauses were UNRESOLVED for human review. The other driver's activity, the previous year's event and the accidental collision retained coverage and the EUR 375.50 deductible.

The adapter reported 5,557 input tokens and 917 output tokens in total. Median adapter time was 2.248 seconds per request, ranging from 1.227 to 3.211 seconds.

**Scope.** These six handpicked development cases test three specific distinctions. A single run cannot establish accuracy on unseen claims, repeatability or the frequency of unnecessary referrals. The trial exercises the Java review path directly. It does not measure end-to-end HTTP latency.

### Running the live trial

For an authorized live check only, run `python3 -B evaluation/narrative_trial.py --live` for the original cases or `python3 -B evaluation/narrative_trial.py --follow-up --live` for the follow-up. Use a private terminal after the offline check. Inspect the preview. Press Return to cancel. Continuing requires the exact confirmation and a hidden local key. The runner verifies the selected claim text against each preview and sends at most six paid requests per invocation, one per example, to the same adapter. No policy, targets or baseline results enter the prompt. Any provider or validation error stops the trial without retry. Repeating the command can incur new charges.

Read `facts` as exact matches to the expected finding list, including actor, polarity, timing and verbatim source. Read `outcomes` as matches to the decision, referral, amount and exclusion targets. Count unfinished cases as misses. A correct outcome with a wrong extracted fact is still an extraction error. The test runner lives outside the application JAR.

### Narrative safeguards

- `anthropic-narrative` uses `narrative-review-v1` and a separate digest list because it can disclose a broader range of prose. The existing transport, size limits and error responses apply. Use only individually inspected synthetic inputs. These filters cannot guarantee anonymity.
- The profile skips firm denials, known non-drivers, missing collision or vehicle evidence and policies without a supported intent or competition term. It considers only complete, single-line incident narratives or unrecognized passages. It omits structured fields, wrapped passages, digits and sensitive markers. Detected instruction language in a candidate line blocks review. Skipped text may contain important context.
- The closed schema admits only `RACE_PARTICIPATION` and `INTENTIONAL_DAMAGE`. A quote must exactly match a sent line. Java checks wording, subject, timing and negation. An invalid finding rejects the batch. These checks can miss subtle errors or reject a valid paraphrase.
- Only a driver finding at incident time with affirmative or uncertain polarity can raise a new question. Java looks up the clause in the policy and keeps existing exclusions. A model cannot apply an exclusion, lift an existing review or award money. Human review must resolve any new question. An empty answer leaves the baseline unchanged, including any errors.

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

Live review requires separate spending approval and confirmation of an authorized API workspace. Never enable it for real claims, confidential documents or private checks. For the server, use process environment variables only. The standalone narrative trial prompts locally instead. Do not put keys in command lines, examples, logs, Git, CI or chat.

| Setting | Server behavior |
|---|---|
| `CLAIM_REVIEW_MODE` | Unset or `off` for offline use. Both `anthropic` and `anthropic-narrative` require `127.0.0.1`, approved digests and a key at startup. |
| `CLAIM_REVIEW_MODEL` | Defaults to `claude-sonnet-5-5`. Check [model availability](https://platform.claude.com/docs/en/models/overview) for the approved workspace. |
| `CLAIM_NARRATIVE_ALLOWLIST` | Only for `anthropic-narrative`. Same format as below. Approval for the original profile does not carry over. |
| `CLAIM_REVIEW_ALLOWLIST` | Only for `anthropic`. Comma-separated lowercase SHA-256 digests of 1–100 operator-reviewed synthetic claim bodies. No spaces. |
| `ANTHROPIC_API_KEY` | Supply privately through the process environment only for an authorized live run. |

To approve an invented fixture, inspect its complete contents and run `shasum -a 256 examples/review/driver.txt` or the equivalent for the new file. Put only its digest in the operator's allowlist and restart. Upload with `jq -Rs` so trailing newlines survive. Changing a single byte requires new approval. No REST field can configure the provider or authorize disclosure.

For a future five-case smoke test, write down expected outcomes first. Use fresh synthetic cases covering paid work with unclear permission, work by the other driver, expired cover with possible replacement, valid cover cancelled later and an embedded instruction. Run all five offline first. After authorization, use a separate counter outside the model to limit the operator to five assisted validations, one per pair. Stop at the first provider error. Do not retry. Record only coarse outcomes, source validity, latency, billed token counts, [estimated cost](https://platform.claude.com/docs/en/about-claude/pricing) and whether each referral helped. Keep tuning cases out of held-out evaluation. Compare missed exclusions, false denials, incorrect waivers and unnecessary referrals separately.
