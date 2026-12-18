"""Mutation checks for the scorer. No application, network or credentials required."""

import io
import unittest
from contextlib import redirect_stdout
from decimal import Decimal
from unittest.mock import patch

import run
from cases import DEVELOPMENT, PAY, WAIVED, CHECK_INSURANCE, NO_BAC


class Checks(unittest.TestCase):
    def setUp(self):
        self.documents = {"POLICY": ("p", ["Grant"]), "CLAIM": ("c", ["", "Accident"])}
        self.result = {
            "decision": "COVERED", "confidence": "HIGH", "requires_review": False,
            "applicable_coverage": "Article 3.2", "applicable_exclusions": [],
            "deductible": {"amount": Decimal("247.35"), "currency": "EUR"},
            "notes": "Collision covered.", "evidence": [
                {"source_type": "POLICY", "document_id": "p", "line": 1, "quote": "Grant", "field": "grant"},
                {"source_type": "CLAIM", "document_id": "c", "line": 2, "quote": "Accident", "field": "loss"},
            ],
        }

    def check(self, target=PAY):
        return run.score(self.result, self.documents, target)

    def test_exact_result(self):
        self.assertEqual(self.check()[1], [])

    def test_invalid_citation(self):
        citation = self.result["evidence"][1]
        for field, value in (("line", 1), ("line", 0), ("document_id", "p"),
                             ("quote", "Accident "), ("source_type", "POLICY"), ("field", "unrecognized")):
            with self.subTest(field=field):
                self.result["evidence"][1] = {**citation, field: value}
                self.assertFalse(self.check()[0]["complete matches"])

    def test_missing_claim_support(self):
        self.result["evidence"].pop()
        self.assertIn("missing CLAIM L2", self.check()[1])

    def test_unjustified_exclusion(self):
        self.result["applicable_exclusions"] = [{"clause": "Article 8", "status": "UNRESOLVED"}]
        self.assertFalse(self.check()[0]["complete matches"])

    def test_one_cent_and_wrong_currency(self):
        for amount, currency in (("247.34", "EUR"), ("247.35", "USD")):
            self.result["deductible"] = {"amount": Decimal(amount), "currency": currency}
            self.assertTrue(self.check()[0]["deductible mismatches"])

    def test_missing_amount_is_not_zero(self):
        self.result["deductible"] = None
        self.assertTrue(self.check(WAIVED)[0]["waiver mismatches"])

    def test_confident_coverage_can_still_miss_a_review(self):
        metrics, _ = self.check(CHECK_INSURANCE)
        self.assertTrue(metrics["decision matches"])
        self.assertTrue(metrics["missed reviews"])
        self.assertFalse(metrics["complete matches"])

    def test_wrong_decision_direction(self):
        self.assertTrue(self.check(NO_BAC)[0]["false approvals"])
        self.result["decision"] = "NOT_COVERED"
        self.assertTrue(self.check()[0]["false denials"])

    def test_failed_requests_stay_in_denominator(self):
        output = io.StringIO()
        with patch.object(run, "assess", side_effect=TimeoutError), patch.object(run, "post"), redirect_stdout(output):
            self.assertFalse(run.evaluate(1234, list(DEVELOPMENT[0].variants())))
        self.assertIn("technical failures: 2/2", output.getvalue())
        self.assertIn("complete matches: 0/2", output.getvalue())


if __name__ == "__main__":
    unittest.main()
