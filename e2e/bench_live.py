#!/usr/bin/env python3
"""S5.20 live benchmark: real Kiro agent sessions, stock built-ins vs Dylext, at most once a day (Python 3.6).

Each run is `kiro-cli chat --no-interactive --output-format stream-json`; the ACP event stream gives per-turn credits,
context tokens, every tool call, elapsed time and the final answer, which is scored against the grep truth of e2e/bench.py.
Both arms get the same task text; only the trusted tools differ (stock: read; dylext: read + shell for `dx`).
Sessions run in throwaway git worktrees, so a session cannot change the real repos.

Run: python3 e2e/bench_live.py [--tasks 10] [--reps 1] [--model claude-sonnet-5.5] [--credit-cap 30] [--force]
"""
import argparse
import datetime
import json
import os
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bench  # noqa: E402  (TASKS, grep truth, bootstrap CI)

DX = os.path.join(os.path.dirname(HERE), "agents", "tester", "dx")
OUT_DIR = os.path.join(HERE, "bench-live")
WORK = "/tmp/tester-bench-live"
TASK = ("List every Java source file (path relative to the repository root) that references the class `{cls}`, i.e. "
        "the files to review if its public API changes. Do not modify anything. End your answer with a line `FILES:` "
        "followed by one path per line and nothing else.")
ARMS = {
    "stock": {"trust": "read", "hint": "Use your built-in file tools."},
    "dylext": {"trust": "read,shell",
               "hint": "The repository is indexed in Dylext as repo `{repo}`. Prefer `" + DX + " analyze_impact "
                       "'{{\"repo\":\"{repo}\",\"symbol\":\"{cls}\"}}'` and other `" + DX + " <tool> '<json>'` calls "
                       "(`" + DX + " tools` lists them) over reading files."},
}


def worktree(repo_root):
    dst = os.path.join(WORK, os.path.basename(repo_root.rstrip("/")))
    if not os.path.isdir(dst):
        os.makedirs(WORK, exist_ok=True)
        subprocess.run(["git", "-C", repo_root, "worktree", "add", "-q", "--detach", dst, "HEAD"], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    head = subprocess.run(["git", "-C", repo_root, "rev-parse", "HEAD"], stdout=subprocess.PIPE,
                          universal_newlines=True).stdout.strip()
    subprocess.run(["git", "-C", dst, "checkout", "-q", "--force", "--detach", head], stdout=subprocess.DEVNULL,
                   stderr=subprocess.DEVNULL)   # same revision Dylext indexed; drops edits a session made
    return dst


def session(cwd, prompt, model, trust, timeout_s):
    t0 = time.time()
    cmd = ["kiro-cli", "chat", "--no-interactive", "--output-format", "stream-json", "--trust-tools=" + trust,
           "--model", model, prompt]
    try:
        p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=timeout_s)
        lines = p.stdout.decode("utf-8", "replace").splitlines()
    except subprocess.TimeoutExpired as e:
        lines = (e.stdout or b"").decode("utf-8", "replace").splitlines()
    credits, calls, tool_names, final, pct = 0.0, 0, [], "", 0.0
    for line in lines:
        try:
            e = json.loads(line)
        except ValueError:
            continue
        if e.get("type") == "runFinished":
            final = e.get("data", {}).get("finalText", "") or final
            continue
        u = e.get("data", {}).get("update", {})
        kind = u.get("sessionUpdate")
        meta = u.get("_meta", {}).get("kiro", {})
        if kind == "tool_call" and meta.get("toolId") != "fetch_cloud_config":   # client bootstrap, not the agent
            calls += 1
            tool_names.append(meta.get("toolId") or u.get("title", "?"))
        for s in meta.get("promptTurnSummaries", []):
            credits += float(s.get("usage", 0))
        usage = meta.get("contextUsage", {}).get("usagePercentage")
        if usage is not None:
            pct = max(pct, float(usage))
    return {"credits": round(credits, 4), "toolCalls": calls, "tools": tool_names,
            "contextTokens": int(pct / 100.0 * window(model)), "peakContextPct": round(pct, 3),
            "seconds": round(time.time() - t0, 1), "finalText": final}


_WINDOWS = {}


def window(model):
    if model not in _WINDOWS:
        try:
            p = subprocess.run(["kiro-cli", "chat", "--list-models", "-f", "json"], stdout=subprocess.PIPE,
                               stderr=subprocess.DEVNULL, timeout=60)
            for m in json.loads(p.stdout.decode()).get("models", []):
                _WINDOWS[m["model_id"]] = int(m.get("context_window_tokens", 0))
        except (ValueError, subprocess.TimeoutExpired, OSError):
            pass
    return _WINDOWS.get(model, 0)


def answered_files(text):
    if "FILES:" not in text:
        return set()
    body = text.rsplit("FILES:", 1)[1]
    return {l.strip().strip("`").lstrip("./") for l in body.splitlines() if l.strip().endswith(".java")}


def truth(root, cls):
    return {l.split(":", 1)[0] for l in bench.grep_hits(root, cls)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tasks", type=int, default=10)
    ap.add_argument("--reps", type=int, default=1)
    ap.add_argument("--model", default="claude-sonnet-5.5")
    ap.add_argument("--credit-cap", type=float, default=30.0)
    ap.add_argument("--timeout", type=int, default=900)
    ap.add_argument("--arms", default="stock,dylext")
    ap.add_argument("--force", action="store_true", help="run even if today's result exists")
    a = ap.parse_args()
    day = datetime.date.today().isoformat()
    os.makedirs(OUT_DIR, exist_ok=True)
    out = os.path.join(OUT_DIR, day + ".jsonl")
    if os.path.exists(out) and not a.force:
        print("already ran today: %s (use --force)" % out)
        return
    step = max(1, len(bench.TASKS) // a.tasks)
    tasks = bench.TASKS[::step][:a.tasks]
    spent, rows = 0.0, []
    with open(out, "w") as f:
        for repo, root, cls in tasks:
            cwd = worktree(root)
            want = truth(root, cls)
            for rep in range(a.reps):
                for arm in a.arms.split(","):
                    if spent >= a.credit_cap:
                        print("credit cap %.1f reached; stopping" % a.credit_cap)
                        break
                    cfg = ARMS[arm]
                    prompt = TASK.format(cls=cls) + "\n\n" + cfg["hint"].format(repo=repo, cls=cls)
                    r = session(cwd, prompt, a.model, cfg["trust"], a.timeout)
                    got = answered_files(r.pop("finalText"))
                    hit = len(got & want)
                    row = dict(day=day, model=a.model, arm=arm, repo=repo, cls=cls, rep=rep, truthFiles=len(want),
                               answered=len(got), recall=round(hit / float(len(want)), 3) if want else None,
                               precision=round(hit / float(len(got)), 3) if got else 0.0, **r)
                    spent += r["credits"]
                    rows.append(row)
                    f.write(json.dumps(row) + "\n")
                    f.flush()
                    print("%-7s %-12s %-34s credits %.2f calls %2d recall %s precision %s %ss" % (
                        arm, repo, cls, r["credits"], r["toolCalls"], row["recall"], row["precision"], r["seconds"]))
    summary(rows, out)


def summary(rows, out):
    by = {}
    for r in rows:
        by.setdefault((r["repo"], r["cls"]), {}).setdefault(r["arm"], []).append(r)
    report = {"sessions": len(rows), "creditsTotal": round(sum(r["credits"] for r in rows), 2)}
    for metric in ("credits", "toolCalls", "contextTokens", "recall"):
        deltas = []
        for arms in by.values():
            if "stock" in arms and "dylext" in arms:
                s = [x[metric] for x in arms["stock"] if x[metric] is not None]
                d = [x[metric] for x in arms["dylext"] if x[metric] is not None]
                if s and d:
                    deltas.append(sum(d) / len(d) - sum(s) / len(s))
        if deltas:
            lo, hi = bench.bootstrap_ci(deltas)
            report[metric] = {"pairs": len(deltas), "meanDelta(dylext-stock)": round(sum(deltas) / len(deltas), 3),
                              "ci95": [round(lo, 3), round(hi, 3)]}
    with open(out.replace(".jsonl", ".summary.json"), "w") as f:
        json.dump(report, f, indent=1)
    print(json.dumps(report))


if __name__ == "__main__":
    main()
