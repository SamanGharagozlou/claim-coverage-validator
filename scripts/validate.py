"""Send a policy file and a claim file through the running service and print the verdict.

Usage:
    python3 scripts/validate.py POLICY_FILE CLAIM_FILE [--url http://127.0.0.1:8080] [--json]

Standard library only. The service must already be running (./mvnw spring-boot:run).
"""

import argparse
import json
import sys
import urllib.error
import urllib.request
from decimal import Decimal


def post(url, path, payload):
    request = urllib.request.Request(
        f"{url}/{path}", data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=300) as response:
            return response.status, json.loads(response.read(), parse_float=Decimal)
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"{}", parse_float=Decimal)


def validate(url, policy_text, claim_text):
    """Returns (http_status, body) for one policy/claim pair."""
    status, body = post(url, "policies", {"text": policy_text})
    if status != 201:
        return status, body
    policy_id = body["policy_id"]
    status, body = post(url, "claims", {"text": claim_text})
    if status != 201:
        return status, body
    return post(url, "validate", {"policy_id": policy_id, "claim_id": body["claim_id"]})


def summary(status, verdict):
    if status != 200:
        return f"HTTP {status}: {verdict.get('code')} {verdict.get('error')}"
    deductible = verdict.get("deductible")
    money = f"{deductible['currency']} {deductible['amount']}" if deductible else "none"
    exclusions = ", ".join(f"{e['article']} ({e['status']})" for e in verdict["applicable_exclusions"]) or "none"
    lines = [
        f"decision:    {verdict['decision']}   confidence: {verdict['confidence']}   review: {verdict['requires_review']}",
        f"coverage:    {', '.join(c['article'] for c in verdict['applicable_coverage']) or 'none'}",
        f"exclusions:  {exclusions}",
        f"deductible:  {money}",
        f"model calls: {verdict['trace']['model_runs']}   payout check: {verdict['trace']['payout_check']}",
        "notes:",
        *[f"  - {note}" for note in verdict["notes"]],
        "evidence:",
        *[f"  - [{e['source']}{' ' + e['article'] if e.get('article') else ''}] \"{e['quote']}\""
          for e in verdict["evidence"]],
    ]
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("policy")
    parser.add_argument("claim")
    parser.add_argument("--url", default="http://127.0.0.1:8080")
    parser.add_argument("--json", action="store_true", help="print the raw JSON response")
    args = parser.parse_args()
    with open(args.policy, encoding="utf-8") as p, open(args.claim, encoding="utf-8") as c:
        status, verdict = validate(args.url, p.read(), c.read())
    print(json.dumps(verdict, indent=2, ensure_ascii=False, default=str) if args.json else summary(status, verdict))
    return 0 if status == 200 else 1


if __name__ == "__main__":
    sys.exit(main())
