#!/usr/bin/env python3
"""Poor-man's mutation test (PIT is not available offline): flips one operator at a time in the
workflow classes and checks that the *FromSpecTest suite fails. A surviving mutant = a test gap.

Run: python3 e2e/mutate.py [--n 60] [--seed 7] [--out e2e/mutation-results.json]
Needs `source env.sh` (JDK 21). The source file is restored after every mutant, even on Ctrl-C.
"""
import argparse
import json
import os
import random
import re
import subprocess

APP = "src/main/java/io/github/vedmider/dylext/application/"
TARGETS = ["RequestResolver", "AnalysisOrchestrator", "EnvelopeFitter", "EvidenceAssembler", "EvidenceRanker",
           "AnalyzeImpactService", "ExplainSymbolService", "PrepareImplementationContextService",
           "GetEvidenceService", "AnalysisPersister", "IndexNotReady"]
RULES = [(r"==", "!="), (r"!=", "=="), (r">=", ">"), (r"<=", "<"), (r"&&", "||"), (r"\|\|", "&&"),
         (r"return true;", "return false;"), (r"return false;", "return true;"),
         (r"\.isEmpty\(\)", ".isEmpty() == false"), (r"\bmin\(", "max("), (r"\bmax\(", "min(")]
TIMEOUT_S = 600
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def mutants(path):
    out = []
    for no, line in enumerate(open(path, encoding="utf-8").read().split("\n")):
        s = line.strip()
        if s.startswith(("//", "*", "/*", "import ", "@")) or "log." in s or "throw " in s:
            continue
        for pat, rep in RULES:
            for m in re.finditer(pat, line):
                out.append((no, m.start(), m.end(), rep, s))
    return out


def run_tests(its=None):
    cmd = ["mvn", "-B", "-o", "-q", "test", "-Dtest=*FromSpecTest"] if not its else [
        "mvn", "-B", "-o", "-q", "verify", "-Dtest=*Test", "-Dit.test=" + its, "-Dsurefire.failIfNoSpecifiedTests=false"]
    env = dict(os.environ, DOCKER_HOST="unix:///var/run/docker.sock", DOCKER_API_VERSION="1.43")
    try:
        p = subprocess.run(cmd, cwd=ROOT, env=env,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True,
                           timeout=TIMEOUT_S)
    except subprocess.TimeoutExpired:
        return False, "TIMEOUT (a hanging mutant counts as killed)"
    return p.returncode == 0, p.stdout


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=60)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--out", default=None)
    ap.add_argument("--targets", default="", help="comma list of application classes (default: TARGETS)")
    ap.add_argument("--its", default="", help="also run these ITs per mutant (failsafe -Dit.test pattern)")
    a = ap.parse_args()
    pool = []
    for t in (a.targets.split(",") if a.targets else TARGETS):
        f = APP + t + ".java"
        pool += [(f,) + m for m in mutants(os.path.join(ROOT, f))]
    random.Random(a.seed).shuffle(pool)
    ok, _ = run_tests(a.its)
    if not ok:
        raise SystemExit("baseline FromSpec suite is not green; refusing to mutate")
    rows = []
    for f, no, c0, c1, rep, src in pool[:a.n]:
        path = os.path.join(ROOT, f)
        orig = open(path, encoding="utf-8").read()
        lines = orig.split("\n")
        lines[no] = lines[no][:c0] + rep + lines[no][c1:]
        try:
            open(path, "w", encoding="utf-8").write("\n".join(lines))
            passed, out = run_tests(a.its)
        finally:
            open(path, "w", encoding="utf-8").write(orig)
        compiled = "COMPILATION ERROR" not in out
        status = "SURVIVED" if passed else ("KILLED" if compiled else "INVALID")
        rows.append({"file": f.split("/")[-1], "line": no + 1, "to": rep, "src": src, "status": status})
        print("%-9s %s:%d  %s" % (status, rows[-1]["file"], no + 1, src[:80]), flush=True)
    valid = [r for r in rows if r["status"] != "INVALID"]
    killed = sum(r["status"] == "KILLED" for r in valid)
    print("mutation score: %d/%d = %.2f (invalid skipped: %d)" % (killed, len(valid),
                                                                   killed / float(max(1, len(valid))), len(rows) - len(valid)))
    if a.out:
        json.dump({"score": killed / float(max(1, len(valid))), "rows": rows}, open(a.out, "w"), indent=1)


if __name__ == "__main__":
    main()
