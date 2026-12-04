#!/usr/bin/env python3
"""UC-G30.5: Postgres vs SQLite on one repo and machine, runs alternated (pg, sqlite, pg, sqlite, ...).

Each run: a fresh store, a full `index`, then N timed calls of search_symbols, outline, analyze_impact.
Run (Python 3.6+):  DB_URL=jdbc:postgresql://localhost:55433/dylext python3 e2e/store_ab.py --root <repo> --rounds 2
Postgres runs need DB_URL of an empty, throwaway database (e2e/run.sh-style container); the script clears the repo
between runs. Output: one JSON line per run and a summary (medians) on stdout; --out writes the JSON.
"""
import argparse
import json
import os
import subprocess
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAR = os.environ.get("DYLEXT_JAR", os.path.join(ROOT, "target", "dylext-0.2.0.jar"))


class Server(object):
    def __init__(self, args, env):
        self.p = subprocess.Popen(["java", "-jar", JAR, "--dylext.mcp.stdio=true"] + args, stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, universal_newlines=True,
                                  bufsize=1, env=env)
        self.n = 0
        self.call_raw("initialize", {})

    def call_raw(self, method, params):
        self.n += 1
        self.p.stdin.write(json.dumps({"jsonrpc": "2.0", "id": self.n, "method": method, "params": params}) + "\n")
        self.p.stdin.flush()
        while True:
            line = self.p.stdout.readline()
            if not line:
                raise RuntimeError("server exited")
            try:
                msg = json.loads(line)
            except ValueError:
                continue
            if msg.get("id") == self.n:
                return msg

    def tool(self, name, args):
        r = self.call_raw("tools/call", {"name": name, "arguments": args})
        if "error" in r:
            raise RuntimeError("%s: %s" % (name, r["error"]))
        return r["result"]["content"][0]["json"]

    def close(self):
        self.p.kill()


def median(xs):
    s = sorted(xs)
    return s[len(s) // 2] if s else None


def run(store, root, repo, calls):
    env = dict(os.environ)
    if store == "sqlite":
        db = os.path.join(tempfile.mkdtemp(prefix="tester-ab-"), "ab.db")
        args = ["--spring.profiles.active=sqlite", "--dylext.sqlite.path=" + db]
    else:
        env.update(DB_USERNAME=os.environ.get("DB_USERNAME", "dylext"),
                   DB_PASSWORD=os.environ.get("DB_PASSWORD", "dylext"))
        args = []
    s = Server(args + ["--dylext.semantic.enabled=false"], env)
    try:
        t0 = time.time()
        res = s.tool("index", {"repo": repo, "root": root})
        index_s = time.time() - t0
        hits = s.tool("search_symbols", {"repo": repo, "query": "Manager", "topK": 20, "contractVersion": 1})
        ids = [h["id"] for h in hits][:calls] or [None]
        timing = {"search_symbols": [], "outline": [], "analyze_impact": []}
        for i in range(calls):
            sid = ids[i % len(ids)]
            for tool, args in (("search_symbols", {"repo": repo, "query": "Service", "topK": 10}),
                               ("outline", {"repo": repo, "path": sid.split(":", 2)[1]} if sid else None),
                               ("analyze_impact", {"symbolId": sid} if sid else None)):
                if args is None:
                    continue
                t = time.time()
                s.tool(tool, args)
                timing[tool].append((time.time() - t) * 1000)
        return {"store": store, "indexSeconds": round(index_s, 1), "symbols": res.get("symbols"),
                "medianMs": {k: round(median(v), 1) for k, v in timing.items() if v}}
    finally:
        s.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True)
    ap.add_argument("--repo", default="ab")
    ap.add_argument("--rounds", type=int, default=2)
    ap.add_argument("--calls", type=int, default=20)
    ap.add_argument("--out", default="")
    a = ap.parse_args()
    rows = []
    for r in range(a.rounds):
        for store in ("pg", "sqlite"):
            row = run(store, a.root, "%s%d%s" % (a.repo, r, store), a.calls)
            print(json.dumps(row), flush=True)
            rows.append(row)
    for store in ("pg", "sqlite"):
        mine = [x for x in rows if x["store"] == store]
        print("%-6s index %ss | search %s ms | outline %s ms | analyze %s ms" % (
            store, median([x["indexSeconds"] for x in mine]),
            median([x["medianMs"].get("search_symbols") for x in mine]),
            median([x["medianMs"].get("outline") for x in mine]),
            median([x["medianMs"].get("analyze_impact") for x in mine])))
    if a.out:
        json.dump(rows, open(a.out, "w"), indent=1)


if __name__ == "__main__":
    main()
