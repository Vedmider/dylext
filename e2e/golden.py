#!/usr/bin/env python3
"""S0.5 graph-correctness golden set (Python 3.6). Labeled fixtures per language -> precision/recall of
analyze_impact (callers, tests) and recall of search_symbols, against labels true BY CONSTRUCTION.
Run: python3 e2e/golden.py [--out e2e/golden-baseline.json] [--strict]   (talks to the gateway on :18070)
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
GATEWAY = "http://localhost:18070/mcp"


def mcp(name, args):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                       "params": {"name": name, "arguments": args}}).encode()
    req = urllib.request.Request(GATEWAY, data=body, headers={"Content-Type": "application/json"})
    r = json.loads(urllib.request.urlopen(req, timeout=120).read().decode())
    if "error" in r:
        return None, r["error"]
    return r["result"]["content"][0]["json"], None


def short(sym):
    """'Class#member(args)' / 'name(args)' -> the bare member name."""
    s = sym.split("(")[0]
    return s.split("#")[-1].split(".")[-1]


def prf(got, want):
    got, want = set(got), set(want)
    tp = len(got & want)
    p = 1.0 if not got else tp / float(len(got))
    r = 1.0 if not want else tp / float(len(want))
    return p, r


def avg(xs):
    return round(sum(xs) / float(len(xs)), 2)


def score_language(lang, spec, work):
    root = os.path.join(work, lang)
    shutil.copytree(os.path.join(HERE, "golden", spec["repoDir"]), root)
    for c in (["git", "init", "-q"], ["git", "add", "-A"],
              ["git", "-c", "user.email=t@t", "-c", "user.name=t", "-c", "commit.gpgsign=false",
               "commit", "-q", "-m", "golden"]):
        subprocess.check_call(c, cwd=root)
    repo = "golden-%s-%d" % (lang, os.getpid())
    mcp("index", {"repo": repo, "root": root})
    found = 0
    for name in spec["symbols"]:
        hits, _ = mcp("search_symbols", {"repo": repo, "query": name, "topK": 10})
        if any(h["name"] == name for h in (hits or [])):
            found += 1
    cp, cr, tp, tr, detail = [], [], [], [], {}
    for target, want in spec["targets"].items():
        env, err = mcp("analyze_impact", {"repo": repo, "symbol": target, "limit": 100})
        if err:
            detail[target] = "ERR %s" % (err.get("data") or err.get("message"))
            cp.append(0.0), cr.append(0.0), tp.append(0.0), tr.append(0.0)
            continue
        rows = env["payload"]["evidence"]
        got_c = [short(r["sym"]) for r in rows if r["cat"] == "caller"]
        got_t = [short(r["sym"]) for r in rows if r["cat"] == "test_ref"]
        p1, r1 = prf(got_c, want["callers"])
        p2, r2 = prf(got_t, want["tests"])
        cp.append(p1), cr.append(r1), tp.append(p2), tr.append(r2)
        detail[target] = {"callers": got_c, "tests": got_t, "status": env["status"]}
    return {"symbolRecall": round(found / float(len(spec["symbols"])), 2), "callerPrecision": avg(cp),
            "callerRecall": avg(cr), "testPrecision": avg(tp), "testRecall": avg(tr), "detail": detail}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=None)
    ap.add_argument("--strict", action="store_true")
    a = ap.parse_args()
    expected = json.load(open(os.path.join(HERE, "golden", "expected.json")))
    work = tempfile.mkdtemp(prefix="tester-golden-")
    report, failures = {}, []
    try:
        for lang, spec in expected.items():
            report[lang] = score_language(lang, spec, work)
            r = report[lang]
            print("%-7s symbols %.2f | callers P %.2f R %.2f | tests P %.2f R %.2f" % (
                lang, r["symbolRecall"], r["callerPrecision"], r["callerRecall"], r["testPrecision"], r["testRecall"]))
        j = report["java"]
        if min(j["symbolRecall"], j["callerPrecision"], j["callerRecall"], j["testPrecision"], j["testRecall"]) < 1.0:
            failures.append("java must be exact: %s" % {k: v for k, v in j.items() if k != "detail"})
    finally:
        shutil.rmtree(work, ignore_errors=True)
    if a.out:
        json.dump(report, open(a.out, "w"), indent=1, sort_keys=True)
    for f in failures:
        print("GAP:", f)
    if a.strict and failures:
        sys.exit(1)


if __name__ == "__main__":
    main()
