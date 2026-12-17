package io.github.samangharagozlou.claimcoverage;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static io.github.samangharagozlou.claimcoverage.Assessment.Money;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.*;
import static io.github.samangharagozlou.claimcoverage.CoverageRules.Fact.*;

final class DeductibleRules {
    record Result(Money money, String note) {}

    static Result evaluate(Policy policy, Claim claim) {
        Waiver waiver = policy.waiver();
        if (waiver == null) return new Result(policy.deductible(), "");

        boolean inferred = claim.has(STATIONARY) && claim.has(REAR_ENDED) && claim.has(ADMISSION);
        boolean noFault = claim.has(NO_FAULT) || inferred;
        List<String> missing = new ArrayList<>();
        if (claim.has(AT_FAULT) && noFault || inferred && claim.has(MOVING)) missing.add("conflicting fault evidence");
        if (waiver.requiresInsurance() && claim.has(INSURED) && claim.has(UNINSURED)) missing.add("conflicting insurance");
        if (waiver.requiresIdentification() && claim.has(IDENTIFIED) && claim.has(UNIDENTIFIED)) {
            missing.add("conflicting identification");
        }
        boolean needsOther = waiver.requiresInsurance() || waiver.requiresIdentification();
        if (needsOther && claim.has(NO_THIRD_PARTY) && claim.has(THIRD_PARTY)) {
            missing.add("conflicting third-party involvement");
        }
        String label = " " + waiver.clause();
        if (!missing.isEmpty()) return unresolved(label, missing);
        String failure = null;
        if (claim.has(AT_FAULT)) failure = "the policyholder was at fault";
        else if (needsOther && claim.has(NO_THIRD_PARTY)) failure = "no third party was involved";
        else if (waiver.requiresIdentification() && claim.has(UNIDENTIFIED)) failure = "the third party was unidentified";
        else if (waiver.requiresInsurance() && claim.has(UNINSURED)) failure = "the third party was uninsured";
        if (failure != null) {
            return new Result(policy.deductible(), label + " waiver declined because " + failure
                    + ". Standard deductible applies.");
        }

        if (!noFault) missing.add("policyholder fault");
        if (waiver.requiresIdentification() && !claim.has(IDENTIFIED)) missing.add("third-party identification");
        if (waiver.requiresInsurance() && !claim.has(INSURED)) missing.add("third-party insurance");
        if (!missing.isEmpty()) return unresolved(label, missing);

        String basis = inferred ? " No fault inferred from a stationary vehicle hit from behind and the other driver's admission."
                : " The policyholder was explicitly cleared of fault.";
        String conditions = (waiver.requiresIdentification() ? " Identification confirmed." : "")
                + (waiver.requiresInsurance() ? " Insurance confirmed." : "");
        return new Result(new Money(new BigDecimal("0.00"), policy.deductible().currency()),
                " Deductible waived under" + label + "." + basis + conditions);
    }

    private static Result unresolved(String label, List<String> missing) {
        return new Result(null, label + " deductible waiver unresolved. Verify " + String.join(", ", missing) + ".");
    }
}
