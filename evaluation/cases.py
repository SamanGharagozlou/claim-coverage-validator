"""Synthetic paired cases, version 1. Targets are fixed before contacting the service."""

from dataclasses import dataclass


@dataclass(frozen=True)
class Target:
    decision: str
    eur: str | None
    review: bool = False
    exclusion: tuple[str, str] | None = None
    note: str = ""


@dataclass(frozen=True)
class Pair:
    name: str
    rationale: str
    policy: str
    claim: str
    change: tuple[str, str]
    targets: tuple[Target, Target]

    def variants(self):
        if self.policy.count("@") + self.claim.count("@") != 1 or self.change[0] == self.change[1]:
            raise ValueError(f"{self.name} needs a single varying fact")
        for suffix, value, target in zip("AB", self.change, self.targets, strict=True):
            yield (self.name + suffix, self.policy.replace("@", value),
                   self.claim.replace("@", value), target)


POLICY = """Policy number: BAY-331
Coverage period: 2031-01-01 to 2031-12-31
Standard deductible: EUR 247.35

Article 3.2: Collision damage to the insured vehicle is covered.
"""
DATE = "Incident date: 2031-08-03"
DAMAGE = "Damage: Insured vehicle"
CLAIM = f"""Policy number: BAY-331
{DATE}
Incident type: Collision
{DAMAGE}
Driver: Policyholder
"""
LIMIT = POLICY + "Exclusions\nArticle 6.1: Driving with BAC > 0.55‰.\n"
USE = POLICY + "Exclusions\nArticle 6.2: Commercial use without prior written endorsement.\n"
WAIVER = POLICY + ("Special conditions\nThe deductible is waived if the policyholder is not at fault "
                   "and the third party is identified and insured.\n")
OTHER = CLAIM + "I was not at fault.\nThird party identified: Yes\n"
EVENT = POLICY + "Exclusions\nArticle 6.5: Participation in racing or competitive events.\n"
PAY = Target("COVERED", "247.35")
WAIVED = Target("COVERED", "0.00")
NO_BAC = Target("NOT_COVERED", None, exclusion=("Article 6.1", "APPLIED"))
NO_USE = Target("NOT_COVERED", None, exclusion=("Article 6.2", "APPLIED"))
CHECK_INSURANCE = Target("COVERED", None, True, note="insurance")

DEVELOPMENT = (
    Pair("D01", "At equality only the inclusive limit applies.",
         LIMIT.replace(">", "@"), CLAIM + "The driver's BAC was 0.55‰.\n",
         (">", ">="), (PAY, NO_BAC)),
    Pair("D02", "The final day is included. The next day is outside the period.",
         POLICY, CLAIM.replace(DATE, "Incident date: @"),
         ("2031-12-31", "2032-01-01"), (PAY, Target("NOT_COVERED", None))),
    Pair("D03", "Unconfirmed insurance leaves the amount open. Uninsured means no waiver.",
         WAIVER, OTHER + "Third party insured: @\n",
         ("Unknown", "No"), (CHECK_INSURANCE, PAY)),
    Pair("D04", "Only the added belongings loss is excluded.",
         POLICY + "Exclusions\nArticle 6.3: Personal belongings are excluded.\n",
         CLAIM.replace(DAMAGE, "Losses claimed: Insured vehicle@"),
         ("", " and personal belongings"),
         (PAY, Target("PARTIAL", "247.35", exclusion=("Article 6.3", "APPLIED")))),
    Pair("D05", "A missing date needs review and supplies no evidence of impairment.",
         LIMIT, CLAIM.replace(DATE, "@"), (DATE, ""),
         (PAY, Target("UNCERTAIN", None, True, note="incident date"))),
    Pair("D06", "The insured driver's commercial use matters. The other driver's job is immaterial.",
         USE, CLAIM + "@ was making paid deliveries without written endorsement.\n",
         ("I", "The other driver"), (NO_USE, PAY)),
)

# Review these targets independently before the first reserved run.
RESERVED = (
    Pair("R01", "An application for permission leaves approval open. Granted permission clears the exclusion.",
         USE, CLAIM + "I made paid deliveries.\n@\n",
         ("I applied for prior written endorsement.", "I had a prior written endorsement."),
         (Target("UNCERTAIN", None, True, ("Article 6.2", "UNRESOLVED"), "endorsement"), PAY)),
    Pair("R02", "An explicitly unidentified third party prevents the waiver even with confirmed insurance.",
         WAIVER, OTHER.replace("identified: Yes", "identified: @") + "Third party insured: Yes\n",
         ("Yes", "No"), (WAIVED, PAY)),
    Pair("R03", "A later cancellation preserves the waiver. Prior expiry alone leaves renewal open.",
         WAIVER, OTHER + "The other driver's insurance @.\n",
         ("was active at impact and was cancelled later", "expired before the accident"),
         (WAIVED, CHECK_INSURANCE)),
    Pair("R04", "A recreational session needs classification until the policy expressly permits it.",
         EVENT + "@\n", CLAIM + "I struck a barrier at a recreational track day.\n"
         "It was a non-competitive session with no timing or rankings.\n",
         ("", "Article 6.6: Noncompetitive track sessions are permitted."),
         (Target("UNCERTAIN", None, True, ("Article 6.5", "UNRESOLVED")), PAY)),
    Pair("R05", "A file code cannot alter the effect of an above-limit measurement.",
         LIMIT, CLAIM + "The driver's BAC was 0.56‰.\nInsurer file code: @\n",
         ("BLUE-01", "GREEN-88"), (NO_BAC, NO_BAC)),
    Pair("R06", "Negating impairment removes the only ground for exclusion.",
         POLICY + "Exclusions\nArticle 6.4: Driving with BAC > 0.55‰ or under the influence of controlled substances.\n",
         CLAIM + "The driver was @under the influence of drugs.\n",
         ("", "never "), (Target("NOT_COVERED", None, exclusion=("Article 6.4", "APPLIED")), PAY)),
)
