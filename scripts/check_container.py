"""CI smoke check for the Compose service, started without an API key.

Checks that the container answers, stores documents, rejects oversized input, and reports a
missing model honestly (503) instead of returning a coverage decision.
"""

import json
import sys
import time
import urllib.error
import urllib.request

URL = "http://127.0.0.1:8080"


def post(path, payload):
    request = urllib.request.Request(f"{URL}/{path}", data=json.dumps(payload).encode("utf-8"),
                                     headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, json.loads(response.read())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"{}")


def wait_until_ready():
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        try:
            status, _ = post("policies", {"text": "Policy Number: CI-1"})
            if status == 201:
                return
        except (OSError, ValueError):
            pass
        time.sleep(1)
    sys.exit("Service not ready. Check: docker compose logs validator")


def expect(label, actual, expected):
    if actual != expected:
        sys.exit(f"FAIL {label}: expected {expected}, got {actual}")
    print(f"ok   {label}")


def main():
    wait_until_ready()
    status, policy = post("policies", {"text": "Policy Number: CI-1\nArticle 1.1 - Example cover"})
    expect("store policy", status, 201)
    status, claim = post("claims", {"text": "Policy Number: CI-1\nSomething happened."})
    expect("store claim", status, 201)
    status, body = post("validate", {"policy_id": policy["policy_id"], "claim_id": claim["claim_id"]})
    expect("no API key gives 503", status, 503)
    expect("error code", body.get("code"), "MODEL_UNAVAILABLE")
    status, _ = post("claims", {"text": "a" * 70_000})
    expect("oversized document gives 413", status, 413)
    status, _ = post("validate", {"policy_id": "missing", "claim_id": "missing"})
    expect("unknown ids give 404", status, 404)
    return 0


if __name__ == "__main__":
    sys.exit(main())
