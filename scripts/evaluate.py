"""Live evaluation against the real model, through the running service.

Each case starts from a base document and applies exact text edits, so every variant differs
from the base only where intended. Each case runs several times to measure consistency.

Usage:
    python3 scripts/evaluate.py [CASE_FILE ...] [--runs 3] [--workers 4] [--only ID ...]

Case files and results live in evaluation/private/, which git ignores: the cases are built
from the confidential assignment documents. The printed report contains no document text.

Case format (JSON list):
    {"id": "B-wine", "policy": "policy.txt", "claim": "claim-b.txt",
     "policy_edits": [["old", "new"]], "claim_edits": [["old", "new"]],
     "expect": ["UNCERTAIN"],              # acceptable decisions
     "expect_deductible": "0" | null,      # optional: amount, or null for "no deductible"
     "expect_exclusions": ["5.3"],         # optional: articles that must be listed
     "expect_http": 422,                   # optional: expected HTTP status instead of 200
     "why": "one line"}
"""

import argparse
import datetime
import json
import os
import sys
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from validate import validate  # noqa: E402

PAYS = {"COVERED", "PARTIAL"}
UNSET = object()


def load_cases(paths, samples, only):
    cases = []
    for path in paths:
        with open(path, encoding="utf-8") as f:
            for case in json.load(f):
                case["source"] = os.path.basename(path)
                cases.append(case)
    if only:
        cases = [c for c in cases if c["id"] in only]
    for case in cases:
        case["policy_text"] = edited(samples, case["policy"], case.get("policy_edits", []), case["id"])
        case["claim_text"] = edited(samples, case["claim"], case.get("claim_edits", []), case["id"])
    ids = [c["id"] for c in cases]
    duplicates = [i for i, n in Counter(ids).items() if n > 1]
    if duplicates:
        sys.exit(f"Duplicate case ids: {duplicates}")
    return cases


def edited(samples, name, edits, case_id):
    with open(os.path.join(samples, name), encoding="utf-8") as f:
        text = f.read()
    for old, new in edits:
        if old not in text:
            sys.exit(f"Case {case_id}: edit text not found in {name}: {old[:60]!r}")
        text = text.replace(old, new)
    return text


def judge(case, status, body):
    """Returns (passed, decision label, false_approval)."""
    expected_http = case.get("expect_http", 200)
    if status != 200:
        label = f"HTTP{status}"
        return status == expected_http, label, False
    if expected_http != 200:
        return False, body["decision"], body["decision"] in PAYS
    decision = body["decision"]
    expect = set(case["expect"])
    passed = decision in expect
    false_approval = decision in PAYS and not (expect & PAYS)
    want = case.get("expect_deductible", UNSET)
    if passed and want is not UNSET:
        got = body.get("deductible")
        if want is None:
            passed = got is None
        else:
            passed = got is not None and Decimal(str(got["amount"])) == Decimal(str(want))
    for article in case.get("expect_exclusions", []):
        if passed and article not in {e["article"] for e in body["applicable_exclusions"]}:
            passed = False
    return passed, decision, false_approval


def run_one(url, case, attempt):
    start = time.monotonic()
    try:
        status, body = validate(url, case["policy_text"], case["claim_text"])
    except Exception as error:  # network trouble is recorded, not hidden
        return {"id": case["id"], "attempt": attempt, "status": 0, "error": type(error).__name__,
                "passed": False, "label": "ERROR", "false_approval": False, "seconds": 0}
    passed, label, false_approval = judge(case, status, body)
    deductible = body.get("deductible") if status == 200 else None
    return {
        "id": case["id"], "attempt": attempt, "status": status, "label": label, "passed": passed,
        "false_approval": false_approval,
        "deductible": None if deductible is None else str(deductible["amount"]),
        "exclusions": [f"{e['article']}:{e['status']}" for e in body.get("applicable_exclusions", [])],
        "model_runs": body.get("trace", {}).get("model_runs") if status == 200 else None,
        "payout_check": body.get("trace", {}).get("payout_check") if status == 200 else None,
        "model": body.get("trace", {}).get("model") if status == 200 else None,
        "prompt": body.get("trace", {}).get("prompt_version") if status == 200 else None,
        "first_note": (body.get("notes") or [""])[0][:200] if status == 200 else body.get("code"),
        "seconds": round(time.monotonic() - start, 1),
    }


def expected_label(case):
    if case.get("expect_http", 200) != 200:
        return f"HTTP{case['expect_http']}"
    label = "/".join(case["expect"])
    if "expect_deductible" in case:
        d = case["expect_deductible"]
        label += f" ded={'none' if d is None else d}"
    return label


def report(cases, results, runs):
    by_case = {c["id"]: [r for r in results if r["id"] == c["id"]] for c in cases}
    lines = [f"| Case | Expected | Got ({runs} runs) | Pass | Consistent |", "|---|---|---|---|---|"]
    for case in cases:
        rs = sorted(by_case[case["id"]], key=lambda r: r["attempt"])
        got = ", ".join(r["label"] + (f" {r['deductible']}" if r.get("deductible") is not None else "") for r in rs)
        signatures = {(r["label"], r.get("deductible")) for r in rs}
        lines.append(f"| {case['id']} | {expected_label(case)} | {got} | "
                     f"{sum(r['passed'] for r in rs)}/{len(rs)} | {'yes' if len(signatures) == 1 else 'NO'} |")

    total = len(results)
    passed = sum(r["passed"] for r in results)
    should_not_pay = [r for r in results if not (set(next(c for c in cases if c["id"] == r["id"]).get("expect", [])) & PAYS)
                      and next(c for c in cases if c["id"] == r["id"]).get("expect_http", 200) == 200]
    false_approvals = [r for r in results if r["false_approval"]]
    should_pay = [r for r in results if set(next(c for c in cases if c["id"] == r["id"]).get("expect", [])) <= PAYS
                  and next(c for c in cases if c["id"] == r["id"]).get("expect", [])]
    false_denials = [r for r in should_pay if r["label"] == "NOT_COVERED"]
    clear = [r for r in results if "UNCERTAIN" not in next(c for c in cases if c["id"] == r["id"]).get("expect", ["x"])
             and next(c for c in cases if c["id"] == r["id"]).get("expect_http", 200) == 200]
    needless_uncertain = [r for r in clear if r["label"] == "UNCERTAIN"]
    consistent = sum(len({(r["label"], r.get("deductible")) for r in by_case[c["id"]]}) == 1 for c in cases)
    errors = [r for r in results if r["label"] == "ERROR" or (r["status"] not in (200, 422))]
    seconds = [r["seconds"] for r in results if r["status"] == 200]
    model_calls = sum(r["model_runs"] or 0 for r in results)
    doubts = [r for r in results if r.get("payout_check") == "RAISED_DOUBT"]

    def rate(part, whole):
        return f"{len(part)}/{len(whole)} ({100 * len(part) / len(whole):.0f}%)" if whole else "n/a"

    models = sorted({r["model"] for r in results if r.get("model")})
    prompts = sorted({r["prompt"] for r in results if r.get("prompt")})
    summary = [
        f"- Model: {', '.join(models) or 'unknown'}   Prompt: {', '.join(prompts) or 'unknown'}",
        f"- Runs: {total} ({len(cases)} cases x {runs})",
        f"- Correct runs: {passed}/{total} ({100 * passed / total:.0f}%)",
        f"- **False approvals** (paid when it should not): {rate(false_approvals, should_not_pay)}",
        f"- False denials (NOT_COVERED when it should pay): {rate(false_denials, should_pay)}",
        f"- Needless UNCERTAIN (clear case sent to a human): {rate(needless_uncertain, clear)}",
        f"- Consistent cases (same answer every run): {consistent}/{len(cases)}",
        f"- Errors (unexpected HTTP status or network): {len(errors)}",
        f"- Payouts stopped by the check before payout: {len(doubts)}",
        f"- Model calls: {model_calls} (average {model_calls / max(1, len(seconds)):.1f} per validation)",
        f"- Latency per validation: median {sorted(seconds)[len(seconds) // 2] if seconds else 0}s, "
        f"max {max(seconds) if seconds else 0}s",
    ]
    return "\n".join(lines), "\n".join(summary)


def preflight(url, case):
    """One call before the run, so a missing key or a stopped service fails once, clearly."""
    try:
        status, body = validate(url, case["policy_text"], case["claim_text"])
    except OSError as error:
        sys.exit(f"Service not reachable at {url} ({error}). Start it with ./mvnw spring-boot:run")
    if status == 503 or status == 502:
        sys.exit(f"Service answered HTTP {status}: {body.get('code')} {body.get('error')}\n"
                 "Check that ANTHROPIC_API_KEY is set in the terminal that runs the service.")


def main():
    parser = argparse.ArgumentParser(description="Live evaluation through the running service.")
    parser.add_argument("cases", nargs="*", default=["evaluation/private/cases.json"])
    parser.add_argument("--samples", default="samples")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--only", nargs="*")
    parser.add_argument("--url", default="http://127.0.0.1:8080")
    parser.add_argument("--out", default="evaluation/private")
    args = parser.parse_args()

    cases = load_cases(args.cases, args.samples, args.only)
    preflight(args.url, cases[0])
    jobs = [(case, attempt) for attempt in range(1, args.runs + 1) for case in cases]
    print(f"Running {len(cases)} cases x {args.runs} runs = {len(jobs)} validations, {args.workers} at a time...")
    results = []
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        for result in pool.map(lambda job: run_one(args.url, *job), jobs):
            results.append(result)
            mark = "ok  " if result["passed"] else "FAIL"
            flag = "  << FALSE APPROVAL" if result["false_approval"] else ""
            print(f"  {mark} {result['id']:<28} run {result['attempt']}: {result['label']:<12} "
                  f"{result['seconds']:>5}s{flag}", flush=True)

    table, summary = report(cases, results, args.runs)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, f"results-{stamp}.json"), "w", encoding="utf-8") as f:
        json.dump(results, f, indent=2)
    with open(os.path.join(args.out, f"report-{stamp}.md"), "w", encoding="utf-8") as f:
        f.write(f"# Live evaluation {stamp}\n\n{summary}\n\n{table}\n")
    print("\n" + table + "\n\n" + summary)
    print(f"\nSaved: {args.out}/report-{stamp}.md and results-{stamp}.json")
    return 0 if not any(r["false_approval"] for r in results) else 2


if __name__ == "__main__":
    sys.exit(main())
