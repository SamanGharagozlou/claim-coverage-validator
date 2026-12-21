# Coverage decisions and assumptions

[Back to the README](../README.md)

## Decision order

The [controller](../src/main/java/io/github/samangharagozlou/claimcoverage/CoverageController.java) retrieves two immutable uploads by ID. Unknown or wrong-kind IDs return 404. A pair with different usable policy numbers returns 422. For a usable request, the following diagram shows the default [Java assessment](../src/main/java/io/github/samangharagozlou/claimcoverage/CoverageRules.java).

```mermaid
flowchart TD
    P{"Prerequisites complete?"} -->|"No"| U["UNCERTAIN"]
    P -->|"Yes"| D{"Incident in policy period?"}
    D -->|"No"| N["NOT_COVERED"]
    D -->|"Yes"| E{"Claim-wide exclusion?"}
    E -->|"Applies"| N
    E -->|"Unresolved"| U
    E -->|"None"| L{"Losses claimed"}
    L -->|"Belongings unresolved"| U
    L -->|"Vehicle only"| C["COVERED"]
    L -->|"Vehicle covered, belongings excluded"| M["PARTIAL"]
    C --> A["Evaluate deductible on vehicle damage"]
    M --> A
```

A claim-wide exclusion takes precedence over a decision about individual items. For a valid mixed claim, a pending vehicle exclusion can coexist with an applied belongings exclusion. The overall result remains `UNCERTAIN` until the vehicle question is resolved. An unresolved amount can require a human even when the covered component is clear.

## What changes the result

For the [ferry queue report](../examples/motor/queue.txt), hold the incident and [policy](../examples/motor/policy.txt) fixed. The following variants change only the insurance evidence. The policy requires the other driver to be identified and insured, and the policyholder to be free of fault.

| Third-party insurance | Coverage | Deductible | Human review |
|---|---|---|---|
| Yes | COVERED | EUR 0.00 | No |
| No | COVERED | EUR 375.50 | No |
| Unknown | COVERED | Unresolved | Yes |
| Yes, with a separate statement that the policy was inactive at impact | COVERED | Unresolved | Yes |

For a different boundary, compare “I was in a race” with “I was not in a race” under a race exclusion. A denial applies to that activity. Watching a friend participate does not establish that the driver competed. A race reference without a clear participant, such as “Someone was in a race”, needs review when the exclusion applies to participation. A separate affirmative statement about participation remains visible, and conflicting evidence calls for review. The [motor rule tests](../src/test/java/io/github/samangharagozlou/claimcoverage/MotorRulesTest.java) also cover negated use for hire, independent paid deliveries and replacement insurance.

## Supported text

Supply one policy and one incident per pair. Use the document bodies without scenario labels or expected answers. This is a bounded English grammar. The examples and tests illustrate the supported phrases. Arbitrary paraphrases, multiple incidents, unrelated products and unlisted loss combinations need human interpretation.

- Put each reference, date field and EUR deductible on its own line. Common labels include `Policy number`, `Policy no.`, `Coverage period`, `Period of insurance`, `Incident date` and `Date of accident`. Use a colon. Dates accept ISO or English month names, including `29 February 2032` and `April 4, 2028`. Use `to`, `through` or a spaced dash between dates. Both endpoints are inclusive.
- Policy numbers may contain ASCII letters, digits, periods, underscores, slashes and hyphens. At least one letter or digit is required. The exact values `N/A` and `UNKNOWN` are placeholders in any letter case. Comparisons preserve leading zeros, punctuation and case.
- Use EUR or € before or after a nonnegative amount. Use at most two fractional digits. Grouped amounts with decimal fractions such as `1,025.25 EUR` and `€1.025,25` are supported. A single separator followed by three digits is ambiguous.
- Use numbered articles, bullets or the headings `Coverages`, `Exclusions` and `Special conditions`. Wrap clauses or narrative sentences across consecutive lines. Keep separate terms in separate items. The parser normalizes spacing and punctuation for recognition. Each cited physical line keeps its one-based position and exact original text.
- Identify the collision and damage to the insured vehicle through explicit fields or supported narrative wording. Names, addresses and administrative labels supply context. A third party's involvement alone never creates a liability claim. The supported mixed request is `Losses claimed: Insured vehicle and personal belongings` with an express belongings exclusion.
- A vehicle damage grant may list collision alongside other recognized risks in parentheses. A repair estimate naming a recognized vehicle part is taken to describe the insured loss in a single-loss report, unless it indicates a different owner or loss. The estimate does not determine the deductible or payout.
- The parser flags unrecognized policy terms for review and cites them. It recognizes selected facts within narratives and cannot guarantee detection of every qualification in free prose. Use only the documented patterns for decisions and check the quotes. Evidence can include contextual and opposing observations. Only exclusions marked `APPLIED` establish an exclusion.

## Decision conventions

The rules require a usable pair, period, date, grant, standard deductible and evidence for the requested vehicle loss. A date outside the policy period defeats coverage. An established claim-wide exclusion overrides the grant and any component split. An unresolved exclusion without another decisive ground requires review. A deductible by itself cannot produce `PARTIAL`.

- **Intent and vehicle use.** Supported clauses concern intentional damage by the policyholder and commercial use without a written endorsement. Paid deliveries are an example of commercial use. An affirmative prior written endorsement clears that exception. A pending request or silence about permission leaves the matter unresolved when commercial use is established.
- **Paid rides.** A statement that the driver transported passengers for a fare establishes paid use in this prototype. The next question is whether the driver had prior written permission. Sharing fuel costs can be ambiguous and prompts review. A passenger paying for lunch does not establish a fare. Carrying someone does not make the driver a passenger.
- **Reported conduct.** A witness alleging deliberate damage can trigger a question under the relevant exclusion. It cannot establish intent by itself. For supported allegations and ambiguous activity, the parser keeps the source passage and the decision names the lines to inspect. An independent, established exclusion can still decide the claim. These checks cover selected expressions and can miss indirect speech, ambiguous pronouns and shifts in time or speaker.
- **Delivery evidence.** The parser recognizes direct statements such as `I delivered parcels for pay` and `I made a paid delivery`. A denial concerns that activity alone. The other driver's work, an unrelated payment or a missing endorsement alone cannot establish commercial use. Conflicting accounts of paid deliveries and unresolved payment for delivery work can require review. Keep each actor and activity together. Use separate sentences for past and current work. A previous job or last year’s endorsement alone does not establish work or permission at impact. The parser does not resolve arbitrary pronouns or infer payment from a job title.
- **Events.** Competition or time and speed trials can trigger an exclusion. A circuit location alone does not establish racing. If the clause requires a closed venue, the rules also check for evidence that the venue was closed. Under this convention, even untimed, recreational use needs classification under a general competitive-event clause. An express track-session rule can resolve that question.
- **Alcohol and controlled substances.** Evaluate the supplied operator and threshold with `BigDecimal`. A negative report is distinct from silence. In the absence of an indicator, the engine does not presume impairment or require a police report. A material but unresolved reading requires review. Neither state creates an artificial BAC of zero. Evidence of drug impairment can independently trigger a combined clause.
- **Attribution.** A first-person driving account is taken as the policyholder's account. A bare police summary can corroborate an attributed driver measurement for the same incident if there is no competing subject. Equal decimals at different precision retain every citation. Conflicting readings, distinct stated times, unclear subjects or incompatible units require review. Use the same BAC scale throughout. An omitted unit assumes the common scale. There is no unit conversion. Third-party measurements cannot substitute for the driver's measurement.
- **Inferred driver.** In a single-vehicle incident, the rules can infer that the tested policyholder drove if a separate summary corroborates that reading and there is no evidence of another driver or third party. The response discloses the inference. A passenger statement or conflicting account requires review. This assumption can affect a denial. Verify the driver's identity independently before relying on such a result.
- **Deductible.** Only after coverage is established do the rules check the waiver conditions in the policy. For the ferry example, a stationary vehicle hit from behind plus the other driver's admission supports a no-fault inference. This is an explicit assumption. The other party must also be identified and insured under that waiver. An established failed condition retains the standard amount. If only waiver facts are unresolved, the coverage decision stands with `deductible: null`, `confidence: LOW` and `requires_review: true`. A confirmed waiver returns EUR 0.00. An excluded or unresolved claim has no payable deductible.

### Third-party insurance at the incident

For waivers requiring insurance, an unqualified affirmative report is taken to describe the incident. A former insurer or expired policy alone leaves replacement coverage open. Explicit absence of current insurance retains the standard deductible. A policy active at impact can qualify even if it expired later, as can an active replacement. Unknown validity keeps an otherwise covered loss covered and sends the deductible for review. A waiver without an insurance prerequisite does not need this evidence.

Keep the timing and replacement details together in the third-party field or the same narrative sentence. Use relative timing such as `before the collision` or `active at impact`. The service does not check insurer records or reconstruct a sequence of policies from separate dates.

### Following evidence across statements

A recognized sentence such as “It was raining.” used to hide an unsupported sentence on the same line. The parser now checks each statement separated by sentence punctuation and whitespace. It continues extracting later evidence and cites the original lines. Selected background statements can accompany incident evidence without creating a fact. A single sentence can still contain a qualification the parser misses.

Indirect wording about a contest or a purpose to cause damage can raise a question under the corresponding policy clause. The parser distinguishes some past events, spectators and actions by other motorists. These cues alone cannot establish an exclusion.

For example, trying to beat a lap time can prompt a competition question, while driving home from a photography contest does not. The object of an action also matters. Wanting to break a side mirror can raise an intent question. Wanting to break a journey for lunch does not. The parser recognizes a limited set of parts and sentence structures. For a waiver that requires insurance, a recognized certificate exchange or pending confirmation leaves validity for review, even alongside a generic positive answer.

The parser handles one incident per claim. It keeps the original passages when an account mentions a delivery fee and a trip to a buyer in separate statements. These indirect clues can raise a commercial-use question. A reported insurer-issued delivery endorsement with a date strictly before the incident can resolve that question. An issuance date on the same day leaves the order uncertain. The service assumes a matching prior endorsement continued in force unless it recognizes contrary evidence. It does not check insurer records or extend a delivery endorsement to paid rides.

For example, consider an otherwise eligible collision with the other driver's insurance unknown.

| Delivery evidence | Coverage | What the reviewer needs |
|---|---|---|
| A customer delivery and fee with permission unclear | UNCERTAIN | Verify the commercial use and prior permission |
| The same facts with an applicable prior written delivery endorsement | COVERED | Verify the other driver's insurance before deciding the waiver |

The parser also distinguishes an initial refusal to share a name from a later police identification. A short sequence of statements about the same driver can link that identification to an insurer's confirmation of cover at impact. A search in progress does not establish identity. The supported patterns assume a single other driver and cannot reliably resolve arbitrary pronouns or multiple speakers.

If unrecognized claim text is the only issue with prerequisites, the result stays UNCERTAIN. Supported exclusion candidates are shown as UNRESOLVED so the reviewer can inspect them. Unfamiliar policy clauses still block automatic decisions. A blood sample with an unattributed per-mille result can prompt an attribution question but cannot establish driver BAC on its own.

See [narrative tests](../src/test/java/io/github/samangharagozlou/claimcoverage/NarrativeEvidenceTest.java) for supported wording and counterexamples. These rules run locally. Recognized pending insurance passages stay local, including any other statements that share the passage.
