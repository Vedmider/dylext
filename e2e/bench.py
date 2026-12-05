#!/usr/bin/env python3
"""S0.1-S0.4 emulated benchmark: stock grep/read agent vs Dylext workflow tools (Python 3.6).

Each task asks "what references this class?" in a real repo. Arms are scripted agents (deterministic):
  stock-full      grep -rnw, then Read whole files (<=8 files)
  stock-windowed  grep -rnw, then Read a +-15-line window around the first hit per file (<=8 files)
  dylext          analyze_impact(repo, symbol=<class name>, limit=20)  (one call; name resolved server-side)
Measured: discovery tokens served to the agent (ceil(chars/4), the Tokenizer baseline) and discovery calls.
NOT measured: LLM reasoning/completion tokens, or how a real agent deviates from the script.
Run: python3 e2e/bench.py [--port 18070] [--truth class|interface] [--pinned] [--out e2e/bench-results-<truth>.json]
--pinned (UC-G19.13): every repo is read from a detached worktree at the commit in e2e/bench-pins.json (created from
the current HEADs on first use) and indexed as <repo>-pin, so the truth does not drift with new commits.
"""
import argparse
import json
import math
import os
import random
import re
import subprocess
import sys
import urllib.request

TASKS = [  # (repo, root, class name)
    ("dylext", "/local/IdeaProjects/dylext", "FreshnessGate"),
    ("dylext", "/local/IdeaProjects/dylext", "ResponseCache"),
    ("dylext", "/local/IdeaProjects/dylext", "LedgerService"),
    ("dylext", "/local/IdeaProjects/dylext", "SessionService"),
    ("dylext", "/local/IdeaProjects/dylext", "AnalysisOrchestrator"),
    ("dylext", "/local/IdeaProjects/dylext", "RepoPathScopeGuard"),
    ("dylext", "/local/IdeaProjects/dylext", "McpDispatcher"),
    ("sestacon", "/local/IdeaProjects/sestacon", "RetrievalService"),
    ("sestacon", "/local/IdeaProjects/sestacon", "RedisAnswerCache"),
    ("sestacon", "/local/IdeaProjects/sestacon", "EvalHarness"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "CmMediatorClient"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "ConnectionManager"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "CertificateRenewer"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "CertificateRequestClient"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "CertificateExpirationAlarmsManager"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "HttpRequestSender"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "JobQueue"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "JsonQueryUtil"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "AsymmetricKeyCertManager"),
    ("rw-sec-certm", "/local/IdeaProjects/sec-certm", "CipherSuitesProvider"),
]
ZONE_MIN_FILES = 3
CONTENT_KEYS = ("sym", "at", "sig", "content", "uri")
MAX_READS = 8
WINDOW = 15
GREP_LINE_CAP = 250


def tokens(text):
    return int(math.ceil(len(text) / 4.0))


def mcp(port, name, args, timeout=120):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                       "params": {"name": name, "arguments": args}}).encode()
    req = urllib.request.Request("http://localhost:%d/mcp" % port, data=body,
                                 headers={"Content-Type": "application/json"})
    r = json.loads(urllib.request.urlopen(req, timeout=timeout).read().decode())
    if "error" in r:
        raise RuntimeError("%s -> %s" % (name, r["error"]))
    payload = r["result"]["content"][0]["json"]
    return payload, json.dumps(payload, separators=(",", ":"))


PIN_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "bench-pins.json")
PIN_DIR = "/tmp/dylext-bench-pin"


def git(root, *args):
    return subprocess.run(["git", "-C", root] + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          universal_newlines=True, check=True).stdout.strip()


def pin_tasks(port, tasks):
    """Rewrites (repo, root, cls) to frozen worktrees at the pinned commits and indexes each once."""
    pins = json.load(open(PIN_FILE)) if os.path.exists(PIN_FILE) else {}
    changed = False
    out, done = [], {}
    for repo, root, cls in tasks:
        if repo not in done:
            if repo not in pins:
                pins[repo] = git(root, "rev-parse", "HEAD")
                changed = True
            wt = os.path.join(PIN_DIR, repo)
            if not os.path.isdir(wt) or git(wt, "rev-parse", "HEAD") != pins[repo]:
                subprocess.run(["git", "-C", root, "worktree", "remove", "--force", wt], stdout=subprocess.DEVNULL,
                               stderr=subprocess.DEVNULL)
                os.makedirs(PIN_DIR, exist_ok=True)
                git(root, "worktree", "add", "--detach", wt, pins[repo])
            # a first index can outlast the gateway's upstream timeout: set it up on Dylext directly
            mcp(int(os.environ.get("DYLEXT_PORT", "18090")), "index", {"repo": repo + "-pin", "root": wt}, timeout=1800)
            done[repo] = wt
        out.append((repo + "-pin", done[repo], cls))
    if changed:
        with open(PIN_FILE, "w") as f:
            json.dump(pins, f, indent=1, sort_keys=True)
    return out


def java_files(root):
    out = subprocess.run(["grep", "-rlw", "--include=*.java", "-e", "."], cwd=root + "/src",
                         stdout=subprocess.PIPE, universal_newlines=True).stdout
    return [l for l in out.splitlines() if l]


def interfaces_of(root, cls):
    """Project interfaces the class implements: callers often reference only the port (the task's real blast radius)."""
    p = subprocess.run(["grep", "-rlw", "--include=%s.java" % cls, "-e", cls, "src/main"], cwd=root,
                       stdout=subprocess.PIPE, universal_newlines=True)
    out = set()
    for f in p.stdout.split():
        src = open(os.path.join(root, f), encoding="utf-8", errors="replace").read()
        m = re.search(r"class\s+%s\b[^{]*?\bimplements\s+([^{]+)\{" % cls, src)
        for n in (m.group(1).split(",") if m else []):
            n = re.sub(r"<.*", "", n.strip())
            if n and subprocess.run(["grep", "-rlw", "--include=%s.java" % n, "-e", n, "src/main"], cwd=root,
                                    stdout=subprocess.PIPE, universal_newlines=True).stdout.strip():
                out.add(n)
    return sorted(out)


TRUTH = {"mode": "class"}


def grep_hits(root, name):
    names = [name] + (interfaces_of(root, name) if TRUTH["mode"] == "interface" else [])
    cmd = ["grep", "-rnw", "--include=*.java"] + [x for n in names for x in ("-e", n)] + ["src"]
    p = subprocess.run(cmd, cwd=root,
                       stdout=subprocess.PIPE, universal_newlines=True)
    lines = [l for l in p.stdout.splitlines() if l]
    return lines


def window(path, lineno):
    with open(path, encoding="utf-8", errors="replace") as f:
        ls = f.read().splitlines()
    lo, hi = max(0, lineno - 1 - WINDOW), min(len(ls), lineno + WINDOW)
    return "\n".join(ls[lo:hi])


def stock(root, cls, windowed):
    hits = grep_hits(root, cls)
    shown = hits[:GREP_LINE_CAP]
    calls, toks = 1, tokens("\n".join(shown))
    by_file = {}
    for h in hits:
        f, ln = h.split(":", 2)[0], int(h.split(":", 2)[1])
        by_file.setdefault(f, []).append(ln)
    files = sorted(by_file, key=lambda f: -len(by_file[f]))[:MAX_READS]
    for f in files:
        full = os.path.join(root, f)
        txt = window(full, by_file[f][0]) if windowed else open(full, encoding="utf-8", errors="replace").read()
        calls += 1
        toks += tokens(txt)
    return {"calls": calls, "tokens": toks, "files": set(by_file), "read": set(files)}


def content_tokens(rows):
    return sum(tokens(str(r[k])) for r in rows for k in CONTENT_KEYS if r.get(k) is not None)


def analyze(port, repo, cls, extra):
    """analyze_impact by name; on an ambiguous name, retry once with the src/ type id (what an agent does)."""
    args = dict({"repo": repo, "symbol": cls, "limit": 20}, **extra)
    try:
        return mcp(port, "analyze_impact", args) + (1,)
    except RuntimeError as e:
        msg = str(e)
        if "ambiguous symbol name" not in msg:
            raise
        pick = ["%s:%s:%s" % (repo, f, t) for f, t in re.findall(re.escape(repo) + r":([^:,\s]+):([\w.$]+)(?![\w#.$])", msg)
                if f.startswith("src/")]
        if not pick:
            raise
        args["symbol"] = pick[0]
        return mcp(port, "analyze_impact", args) + (2,)


def dylext_full(port, repo, cls):
    """Same question at verbosity=full, for the full-verbosity overhead criterion."""
    env, text, _ = analyze(port, repo, cls, {"verbosity": "full"})
    total = tokens(text)
    rows = env["payload"]["evidence"]
    cols = env["payload"].get("columns")
    if cols:   # S1.11c positional rows
        rows = [dict(zip(cols[:5], r[:5])) for r in rows]
    return {"tokens": total, "overhead": round(1 - content_tokens(rows) / float(total), 3)}


def dylext(port, repo, cls):
    """One call: the agent already has the class name from the task, so it resolves + analyzes at once."""
    env, text, calls = analyze(port, repo, cls, {})
    rows = env["payload"]["evidence"]
    files = {e["at"].rsplit(":", 1)[0] for e in rows}
    total = tokens(text)
    return {"calls": calls, "tokens": total, "files": files, "rowFiles": [e["at"].rsplit(":", 1)[0] for e in rows],
            "overhead": round(1 - content_tokens(rows) / float(total), 3),
            "omitted": sum(o["count"] for o in env.get("omitted", [])), "status": env["status"]}


def pct(a, b):
    return 0.0 if b == 0 else 100.0 * (b - a) / b


def bootstrap_ci(deltas, seed=7, n=4000):
    rnd = random.Random(seed)
    means = sorted(sum(rnd.choice(deltas) for _ in deltas) / float(len(deltas)) for _ in range(n))
    return means[int(0.025 * n)], means[int(0.975 * n)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=18070)
    ap.add_argument("--out", default=None)
    ap.add_argument("--pinned", action="store_true", help="read every repo at the commit in e2e/bench-pins.json")
    ap.add_argument("--truth", choices=("class", "interface"), default="class",
                    help="class: files naming the class; interface: also files naming an implemented port (upper bound)")
    a = ap.parse_args()
    TRUTH["mode"] = a.truth
    rows = []
    for repo, root, cls in (pin_tasks(a.port, TASKS) if a.pinned else TASKS):
        own = {"%s.java" % n for n in [cls] + interfaces_of(root, cls)}   # always exclude port files
        truth = {f for f in {h.split(":", 1)[0] for h in grep_hits(root, cls)}
                 if os.path.basename(f) not in own}
        full, win, dx = stock(root, cls, False), stock(root, cls, True), dylext(a.port, repo, cls)
        dfiles = {f for f in dx["files"] if os.path.basename(f) not in own}
        rows.append({"repo": repo, "class": cls, "truthFiles": len(truth),
                     "stockFull": {k: full[k] for k in ("calls", "tokens")},
                     "stockWindowed": {k: win[k] for k in ("calls", "tokens")},
                     "dylext": {k: dx[k] for k in ("calls", "tokens") if k in dx},
                     "dylextRecall": round(len(dfiles & truth) / float(len(truth)), 2) if truth else 1.0,
                     "dylextPrecision": round(len(dfiles & truth) / float(len(dfiles)), 2) if dfiles else 1.0,
                     "dylextStatus": dx.get("status"), "dylextOmitted": dx.get("omitted", 0),
                     "note": dx.get("note"),
                     "overheadCompact": dx["overhead"], "overheadFull": dylext_full(a.port, repo, cls)["overhead"],
                     "dylextUsefulRows": sum(1 for f in dx["rowFiles"] if f in truth),
                     "stockUsefulReads": len(win["read"] & truth)})
    print("%-22s %5s | %-15s | %-15s | %-9s | recall prec" % ("task", "files", "stock-win t/c", "stock-full t/c", "dylext t/c"))
    for r in rows:
        print("%-22s %5d | %6d/%-7d | %6d/%-7d | %5d/%-3d | %.2f   %.2f" % (
            r["class"], r["truthFiles"], r["stockWindowed"]["tokens"], r["stockWindowed"]["calls"],
            r["stockFull"]["tokens"], r["stockFull"]["calls"], r["dylext"]["tokens"], r["dylext"]["calls"],
            r["dylextRecall"], r["dylextPrecision"]))
    summary = {}
    for arm in ("stockWindowed", "stockFull"):
        tdel = [pct(r["dylext"]["tokens"], r[arm]["tokens"]) for r in rows]
        cdel = [pct(r["dylext"]["calls"], r[arm]["calls"]) for r in rows]
        summary[arm] = {"tokenReductionPct": round(sum(tdel) / len(tdel), 1),
                        "tokenCI95": [round(x, 1) for x in bootstrap_ci(tdel)],
                        "callReductionPct": round(sum(cdel) / len(cdel), 1),
                        "callCI95": [round(x, 1) for x in bootstrap_ci(cdel)]}
    suff = [r for r in rows if r["dylextRecall"] >= 0.8]
    summary["sufficiencyRate"] = round(len(suff) / float(len(rows)), 2)
    summary["meanRecall"] = round(sum(r["dylextRecall"] for r in rows) / len(rows), 2)
    w = summary["stockWindowed"]
    summary["legacyGate"] = {"rule": "SUPERSEDED (S0.4b): >=20% tokens AND >=30% calls, mean over all tasks",
                             "pass": w["tokenReductionPct"] >= 20 and w["callReductionPct"] >= 30}
    zone = [r for r in rows if r["truthFiles"] >= ZONE_MIN_FILES]
    outside = [r for r in rows if r["truthFiles"] < ZONE_MIN_FILES]

    def stats(sel):
        if not sel:
            return {"n": 0}
        t = [pct(r["dylext"]["tokens"], r["stockWindowed"]["tokens"]) for r in sel]
        c = [pct(r["dylext"]["calls"], r["stockWindowed"]["calls"]) for r in sel]
        return {"n": len(sel), "tokenReductionPct": round(sum(t) / len(t), 1),
                "tokenCI95": [round(x, 1) for x in bootstrap_ci(t)],
                "callReductionPct": round(sum(c) / len(c), 1), "callCI95": [round(x, 1) for x in bootstrap_ci(c)]}

    zs = stats(zone)
    repos = sorted({r["repo"] for r in rows})
    summary["gate"] = {
        "rule": "S0.4b: zone (>=%d truth files) >=20%% tokens AND >=30%% calls vs windowed; sufficiency >=0.8 over all"
                % ZONE_MIN_FILES,
        "tasks": len(rows), "repos": repos,
        "zone": dict(zs, **{"pass": zs.get("n", 0) > 0 and zs["tokenReductionPct"] >= 20
                            and zs["callReductionPct"] >= 30}),
        "sufficiency": {"rate": summary["sufficiencyRate"], "pass": summary["sufficiencyRate"] >= 0.8},
        "outsideZone": dict(stats(outside), note="reported, not gated; routing sends these to grep"),
        "provisional": "emulated deterministic arms; confirm with real agent runs"}
    summary["gate"]["pass"] = summary["gate"]["zone"]["pass"] and summary["gate"]["sufficiency"]["pass"]

    def median(xs):
        xs = sorted(xs)
        return None if not xs else (xs[len(xs) // 2] if len(xs) % 2 else (xs[len(xs) // 2 - 1] + xs[len(xs) // 2]) / 2.0)

    full_med = median([r["overheadFull"] for r in rows])
    ratios = []
    for r in rows:
        d = r["dylext"]["tokens"] / float(max(1, r["dylextUsefulRows"]))
        st = r["stockWindowed"]["tokens"] / float(max(1, r["stockUsefulReads"]))
        r["compactCostRatio"] = round(d / st, 3)
        ratios.append(r["compactCostRatio"])
    cr = median(ratios)
    summary["overhead"] = {
        "full": {"n": len(rows), "medianMetadataShare": full_med, "ceiling": 0.20,
                 "pass": full_med is not None and full_med <= 0.20},
        "compactCostRatio": {"n": len(rows), "median": cr, "ceiling": 1.0, "pass": cr is not None and cr <= 1.0,
                             "rule": "dylext tokens per useful row / windowed tokens per useful read"},
        "compactMetadataShareMedian": median([r["overheadCompact"] for r in rows]),
        "legacy": "SUPERSEDED (S0.4b): one 0.20 ceiling for every analysis, measured on n=1"}
    print(json.dumps(summary, indent=1))
    if a.out:
        json.dump({"tasks": rows, "summary": summary}, open(a.out, "w"), indent=1)


if __name__ == "__main__":
    main()
