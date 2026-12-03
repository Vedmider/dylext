#!/usr/bin/env python3
"""S5.11e model A/B (G11 phase e): natural-language code questions, two embedders, same texts (Python 3.6).

Corpus = Dylext `code_corpus` of the dylext repo, production code only; both embedders embed exactly those texts.
A query hits when a top-k symbol's simple name is in its expected set. Reports recall@k, MRR, the paired delta with a
bootstrap CI95, and throughput. Run: python3 e2e/semantic_ab.py [--a http://localhost:18080] [--b http://localhost:18081]
"""
import argparse
import json
import math
import os
import subprocess
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bench  # noqa: E402  (bootstrap_ci)

DX = os.path.join(os.path.dirname(HERE), "agents", "tester", "dx")

QUERIES = [
    ("check that the index reflects HEAD before a read", {"ensureFresh", "FreshnessGate"}),
    ("cache tool responses keyed by the repo epoch", {"ResponseCache", "cacheKey"}),
    ("embed symbols in the background, types first", {"SemanticIndexer", "runOnce"}),
    ("split a camelCase identifier into words", {"words", "fuzzyTokens"}),
    ("record tokens saved against reading whole files", {"recordServed", "LedgerService"}),
    ("fan out an ambiguous call to every overload", {"fanOutAmbiguous", "resolveTypeAware"}),
    ("detect a repository folder that was moved or deleted", {"ensureFresh"}),
    ("map a database outage to a retryable error", {"storeOutage", "dispatch"}),
    ("pair a renamed method with its old version in a diff", {"renamedFrom", "dice", "classify"}),
    ("persist a change set with an expiry", {"PgChangeSetStore", "save"}),
    ("rank evidence rows by distance and certainty", {"EvidenceRanker", "rank", "rankDrafts"}),
    ("parse a call target string into an edge", {"toEdge"}),
    ("extract method skeletons from Java source", {"JavaSkeletonExtractor", "extract"}),
    ("find the declared type of a local variable", {"declaredType", "receiver"}),
    ("approximate nearest neighbour index for vectors", {"ensureAnnIndex", "nearest", "PgEmbeddingStore"}),
    ("call the embedding endpoint over HTTP", {"HttpEmbedderClient", "embed"}),
    ("hybrid search fusing lexical and semantic rankings", {"SemanticSearchService", "run"}),
    ("pick implementation targets for a natural language task", {"PrepareImplementationContextService", "targets"}),
    ("review rules covering changed symbols", {"ReviewRuleResolver", "rulesFor"}),
    ("outbox of index events for other services", {"PgOutboxStore", "IndexEventsService", "after"}),
    ("snapshot of the call graph at a revision", {"SnapshotRecorder", "PgSnapshotStore", "begin"}),
    ("stdio transport guard so stdout carries only JSON-RPC", {"StdioGuard"}),
    ("wait for a target symbol while the repo is still indexing", {"awaitTarget", "IndexNotReady"}),
    ("bind callers already indexed during a cold index", {"bindTargetCallers", "resolvePendingEdgesFor"}),
]


def dx(tool, args):
    p = subprocess.Popen([DX, tool, json.dumps(args)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return json.loads(p.communicate()[0].decode("utf-8", "replace"))


def corpus(repo):
    items, offset = [], 0
    while True:
        page = dx("code_corpus", {"repo": repo, "offset": offset, "limit": 1000})
        items += page.get("items", [])
        offset += 1000
        if offset >= page.get("total", 0):
            break
    return [i for i in items if ":src/main/" in i["symbolId"]]


def embed(base, texts, batch=32):
    out, model = [], None
    for i in range(0, len(texts), batch):
        body = json.dumps({"texts": [t[:8000] for t in texts[i:i + batch]]}).encode()
        req = urllib.request.Request(base + "/api/embed", data=body,
                                     headers={"Content-Type": "application/json", "X-Roles": "indexer"})
        d = json.load(urllib.request.urlopen(req, timeout=600))
        out += d["vectors"]
        model = d["model"]
    return out, model


def norm(v):
    n = math.sqrt(sum(x * x for x in v)) or 1.0
    return [x / n for x in v]


def evaluate(qv, docs, names, k):
    rr, hits = [], []
    for q, (_, want) in zip(qv, QUERIES):
        scores = sorted(((sum(a * b for a, b in zip(q, d)), i) for i, d in enumerate(docs)), reverse=True)[:k]
        rank = next((r + 1 for r, (_, i) in enumerate(scores) if names[i] in want), None)
        rr.append(1.0 / rank if rank else 0.0)
        hits.append(1.0 if rank else 0.0)
    return rr, hits


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--a", default="http://localhost:18080")
    ap.add_argument("--b", default="http://localhost:18081")
    ap.add_argument("--repo", default="dylext")
    ap.add_argument("--k", type=int, default=10)
    ap.add_argument("--out", default="/tmp/tester-semantic-ab.json")
    a = ap.parse_args()
    items = corpus(a.repo)
    texts = [i["text"] for i in items]
    names = [i["symbolId"].rsplit(":", 1)[1].split("#")[-1].split("(")[0].rsplit(".", 1)[-1] for i in items]
    report = {"corpus": len(texts), "queries": len(QUERIES), "k": a.k}
    per = {}
    for label, base in (("a", a.a), ("b", a.b)):
        t = time.time()
        dv, model = embed(base, texts)
        secs = time.time() - t
        qv, _ = embed(base, [q for q, _ in QUERIES])
        rr, hits = evaluate([norm(v) for v in qv], [norm(v) for v in dv], names, a.k)
        per[label] = (rr, hits)
        report[label] = {"model": model, "mrr": round(sum(rr) / len(rr), 3), "recall@k": round(sum(hits) / len(hits), 3),
                         "textsPerSecond": round(len(texts) / secs, 1)}
        print(label, report[label])
    for metric, idx in (("mrr", 0), ("recall@k", 1)):
        deltas = [b - x for x, b in zip(per["a"][idx], per["b"][idx])]
        lo, hi = bench.bootstrap_ci(deltas)
        report[metric + "Delta(b-a)"] = {"mean": round(sum(deltas) / len(deltas), 3), "ci95": [round(lo, 3), round(hi, 3)],
                                        "wins": sum(1 for d in deltas if d > 0), "losses": sum(1 for d in deltas if d < 0)}
    json.dump(report, open(a.out, "w"), indent=1)
    print(json.dumps({k: v for k, v in report.items() if "Delta" in k}))


if __name__ == "__main__":
    main()
