"""Build the service and check paired synthetic reports over loopback HTTP."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
from collections import Counter
from contextlib import contextmanager
from decimal import Decimal
from http.client import HTTPConnection, HTTPException
from pathlib import Path

from cases import DEVELOPMENT, RESERVED

ROOT = Path(__file__).resolve().parents[1]
GRANTS = {"COVERED", "PARTIAL"}
DECISIONS = GRANTS | {"NOT_COVERED", "UNCERTAIN"}


@contextmanager
def service():
    env = dict(os.environ, CLAIM_REVIEW_MODE="off")
    env.pop("ANTHROPIC_API_KEY", None)
    subprocess.run(["./mvnw", "-q", "-B", "clean", "verify"], cwd=ROOT, env=env, check=True)
    jar, = (ROOT / "target").glob("claim-coverage-validator-*.jar")
    command = ["java", "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0",
               "--logging.level.root=INFO", "--spring.output.ansi.enabled=never"]
    with tempfile.TemporaryDirectory() as folder:
        log = Path(folder) / "startup.log"
        with log.open("wb") as stream:
            app = subprocess.Popen(command, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 60
                while app.poll() is None and time.monotonic() < deadline:
                    output = log.read_text(errors="replace")
                    match = re.search(r"Tomcat started on port (\d+)\b", output)
                    if match and "Started ClaimCoverageApplication" in output:
                        yield int(match[1])
                        return
                    time.sleep(0.2)
                raise RuntimeError("Service startup failed\n" + log.read_text(errors="replace")[-1500:])
            finally:
                if app.poll() is None:
                    app.terminate()
                    try:
                        app.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        app.kill()
                        app.wait()


def post(port, endpoint, payload, expected=200):
    connection = HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        connection.request("POST", "/" + endpoint, json.dumps(payload).encode(),
                           {"Content-Type": "application/json"})
        response = connection.getresponse()
        if response.status != expected:
            raise ValueError(f"{endpoint} HTTP {response.status}, expected {expected}")
        if expected >= 400:
            return
        data = json.loads(response.read(), parse_float=Decimal)
        if not isinstance(data, dict):
            raise ValueError(f"{endpoint} expected an object")
        return data
    finally:
        connection.close()


def assess(port, policy, claim):
    pid = post(port, "policies", {"text": policy}, 201)["policy_id"]
    cid = post(port, "claims", {"text": claim}, 201)["claim_id"]
    if pid == cid or not all(isinstance(v, str) and v.strip() for v in (pid, cid)):
        raise ValueError("Invalid upload IDs")
    result = post(port, "validate", {"policy_id": pid, "claim_id": cid})
    return result, {"POLICY": (pid, policy.splitlines()), "CLAIM": (cid, claim.splitlines())}


def evidence_errors(evidence, documents):
    # Every substantive line of these minimal fixtures is required. Headings and metadata are optional.
    required = {(source, i) for source, (_, lines) in documents.items()
                for i, line in enumerate(lines, 1)
                if line and line not in {"Exclusions", "Special conditions"}
                and not line.startswith("Insurer file code:")}
    errors = []
    for i, citation in enumerate(evidence, 1):
        source, n = citation["source_type"], citation["line"]
        if source not in documents or type(n) is not int:
            errors.append(f"citation {i} invalid source or line")
            continue
        doc_id, lines = documents[source]
        if (citation["document_id"] != doc_id or not 1 <= n <= len(lines)
                or citation["quote"] != lines[n - 1] or not isinstance(citation["field"], str)
                or not citation["field"].strip() or citation["field"] == "unrecognized"):
            errors.append(f"citation {i} invalid at {source} L{n}")
        else:
            required.discard((source, n))
    return errors + [f"missing {s} L{n}" for s, n in sorted(required)]


def score(result, documents, target):
    decision, review = result["decision"], result["requires_review"]
    money = result["deductible"]
    if money is not None and (not isinstance(money, dict) or type(money.get("amount")) not in (int, Decimal)):
        raise ValueError("Invalid money object")
    if decision not in DECISIONS or type(review) is not bool or not isinstance(result["evidence"], list):
        raise ValueError("Malformed assessment")
    expected = {
        "decision": target.decision, "requires_review": target.review,
        "confidence": "LOW" if target.review else "HIGH", "applicable_coverage": "Article 3.2",
        "applicable_exclusions": [] if not target.exclusion else [
            {"clause": target.exclusion[0], "status": target.exclusion[1]}],
        "deductible": None if target.eur is None else {"amount": Decimal(target.eur), "currency": "EUR"},
    }
    errors = evidence_errors(result["evidence"], documents)
    for key, value in expected.items():
        actual = result[key]
        if actual != value:
            errors.append(f"{key} expected {value}, got {actual}")
    notes = result["notes"]
    if not isinstance(notes, str) or not notes.strip() or target.note not in notes.lower():
        errors.append(f"check notes, expected {target.note or 'an explanation'}")
    waived = money is not None and money["amount"] == 0
    metrics = {
        "decision matches": decision == target.decision,
        "complete matches": not errors,
        "missed reviews": target.review and not review,
        "unnecessary reviews": review and not target.review,
        "false approvals": decision in GRANTS and target.decision not in GRANTS,
        "false denials": decision == "NOT_COVERED" and target.decision in GRANTS,
        "deductible mismatches": any(e.startswith("deductible ") for e in errors),
        "waiver mismatches": decision in GRANTS and target.decision in GRANTS
        and waived != (target.eur == "0.00"),
    }
    return metrics, errors


ERRORS = (OSError, HTTPException, ValueError, TypeError, KeyError, AttributeError)


def evaluate(port, cases):
    totals = Counter()
    for name, policy, claim, target in cases:
        try:
            result, documents = assess(port, policy, claim)
            metrics, errors = score(result, documents, target)
            amount = result["deductible"]
            value = "null" if amount is None else f"{amount['currency']} {amount['amount']}"
            totals.update(metrics)
            totals["completed"] += 1
            print(name, "MISS" if errors else "PASS", result["decision"], value,
                  "review" if result["requires_review"] else "no review", " | ".join(errors))
        except ERRORS as exc:
            print(name, "ERROR", type(exc).__name__, exc)
            totals["technical failures"] += 1
    n = len(cases)
    for key in ("completed", "decision matches", "complete matches", "technical failures"):
        print(f"{key}: {totals[key]}/{n}")
    for key in ("false approvals", "false denials", "missed reviews", "unnecessary reviews",
                "deductible mismatches", "waiver mismatches"):
        print(f"{key}: {totals[key]}/{totals['completed']} completed")
    try:
        post(port, "claims", {"text": " "}, 400)
        print("Separate input check: blank claim rejected (400)")
    except ERRORS as exc:
        print("Input check failed", exc)
        return False
    return totals["complete matches"] == n and n > 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=["development", "reserved"], default="development")
    parser.add_argument("--preview", action="store_true", help="Print fixtures and expectations without a build or HTTP")
    args = parser.parse_args()
    pairs = DEVELOPMENT if args.suite == "development" else RESERVED
    cases = [case for pair in pairs for case in pair.variants()]
    if len(cases) != 12 or len({case[0] for case in cases}) != 12:
        raise ValueError("Expected 12 unique case IDs per suite")
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    dirty = subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT)
    print("HEAD", revision, "modified checkout" if dirty else "clean checkout")
    for filename in ("cases.py", "run.py"):
        print(filename, "SHA-256", hashlib.sha256(Path(__file__).with_name(filename).read_bytes()).hexdigest())
    print("Suite", args.suite, "rules only", flush=True)
    if args.preview:
        for pair in pairs:
            print(pair.name, pair.rationale)
            for name, policy, claim, target in pair.variants():
                print(name, target, policy, claim, sep="\n")
        return 0
    with service() as port:
        return 0 if evaluate(port, cases) else 1


if __name__ == "__main__":
    raise SystemExit(main())
