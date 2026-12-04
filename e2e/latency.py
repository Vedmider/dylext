#!/usr/bin/env python3
"""Warm p50/p95 of the three workflow tools through the gateway (repeatable form of the T1 latency check)."""
import argparse
import json
import threading
import time
import urllib.request

CALLS = [
    ("analyze_impact", {"repo": "dylext", "symbol": "ResponseCache"}),
    ("explain_symbol", {"repo": "dylext", "symbol": "ResponseCache"}),
    ("prepare_implementation_context", {"repo": "dylext", "query": "invalidate the response cache after sync"}),
]


def call(port, name, args):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                       "params": {"name": name, "arguments": args}}).encode()
    req = urllib.request.Request("http://localhost:%d/mcp" % port, data=body,
                                 headers={"Content-Type": "application/json"})
    t0 = time.time()
    r = json.loads(urllib.request.urlopen(req, timeout=120).read().decode())
    dt = (time.time() - t0) * 1000
    if "error" in r:
        raise RuntimeError("%s -> %s" % (name, r["error"]))
    return dt


def pct(xs, p):
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(round(p / 100.0 * (len(xs) - 1))))]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=18070)
    ap.add_argument("--n", type=int, default=30)
    ap.add_argument("--warmup", type=int, default=3)
    ap.add_argument("--concurrency", type=int, default=1, help="callers in parallel (S5.37 UC-G37.1)")
    a = ap.parse_args()
    out = {}
    for name, args in CALLS:
        for _ in range(a.warmup):
            call(a.port, name, args)
        xs = []
        lock = threading.Lock()

        def worker():
            for _ in range(a.n):
                d = call(a.port, name, args)
                with lock:
                    xs.append(d)

        threads = [threading.Thread(target=worker) for _ in range(a.concurrency)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        out[name] = {"n": len(xs), "concurrency": a.concurrency, "p50ms": round(pct(xs, 50)),
                     "p95ms": round(pct(xs, 95))}
    print(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
