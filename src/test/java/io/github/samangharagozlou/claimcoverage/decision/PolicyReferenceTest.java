package io.github.samangharagozlou.claimcoverage.decision;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PolicyReferenceTest {

    @Test
    void labelledNumbersAreFound() {
        assertEquals("TM-2025-0001", PolicyReference.find(" Policy Number:     TM-2025-0001\n").orElseThrow());
        assertEquals("AB-1", PolicyReference.find("policy no. ab-1").orElseThrow());
        assertEquals("NL-77", PolicyReference.find("Polisnummer: NL-77").orElseThrow());
    }

    @Test
    void differentNumbersConflict() {
        assertTrue(PolicyReference.conflict("Policy Number: A-100", "Policy Number: A-200"));
        assertFalse(PolicyReference.conflict("Policy Number: A-100", "Policy Number: a-100"));
    }

    @Test
    void missingLabelDecidesNothing() {
        assertFalse(PolicyReference.conflict("Policy Number: A-100", "The claim mentions policy A-200 in prose."));
        assertFalse(PolicyReference.conflict("No label here", "Policy Number: A-200"));
    }
}
