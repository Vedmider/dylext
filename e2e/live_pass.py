#!/usr/bin/env python3
"""Final live MCP pass (GAP-FIX-PLAN): each MCP-checkable use case called once through the gateway on a fresh fixture.

Usage: python3 e2e/live_pass.py [--port 18070] [--with-outage]   (--with-outage stops and restarts Sestacon for G11.7)
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request

PORT = 18070
OUT = "/tmp/tester-live"
results = []


def rpc(method, params=None):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params or {}}).encode()
    req = urllib.request.Request("http://localhost:%d/mcp" % PORT, data=body,
                                 headers={"Content-Type": "application/json"})
    return json.loads(urllib.request.urlopen(req, timeout=180).read().decode())


def call(name, args):
    r = rpc("tools/call", {"name": name, "arguments": args})
    with open(os.path.join(OUT, "%02d-%s.json" % (len(os.listdir(OUT)), name)), "w") as f:
        json.dump(r, f, indent=1)
    if "error" in r:
        return False, r["error"]
    content = r.get("result", {}).get("content", [{}])
    data = content[0].get("json") if content else None
    if data is None and content and "text" in content[0]:
        try:
            data = json.loads(content[0]["text"])
        except ValueError:
            data = content[0]["text"]
    return True, data


def record(uc, ok, evidence):
    results.append((uc, "PASS" if ok else "FAIL", evidence))
    print("[%s] %-8s %s" % ("PASS" if ok else "FAIL", uc, str(evidence)[:160]))


def sh(*cmd, cwd=None):
    p = subprocess.run(list(cmd), cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if p.returncode != 0:
        raise RuntimeError("%s: %s" % (" ".join(cmd), p.stdout.decode()[-300:]))
    return p.stdout.decode().strip()


def git(root, *args):
    return sh("git", "-C", root, "-c", "user.email=t@t", "-c", "user.name=t", "-c", "commit.gpgsign=false", *args)


def write(root, rel, text):
    path = os.path.join(root, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)


def rows(env):
    """Evidence rows of a workflow envelope (compact v2 rows or full rows)."""
    if not isinstance(env, dict):
        return []
    found = []
    for key in ("evidence", "rows"):
        v = env.get(key) or (env.get("payload") or {}).get(key)
        if isinstance(v, list):
            found += v
    return found


def text(x):
    return json.dumps(x)


def field(env, key):
    """A field of a tool result: top level first, then the envelope payload."""
    if not isinstance(env, dict):
        return None
    return env.get(key) if key in env else (env.get("payload") or {}).get(key)


FIXTURE = {
    "src/main/java/fx/Store.java": "package fx;\npublic interface Store { void put(String k); }\n",
    "src/main/java/fx/PgStore.java": "package fx;\npublic class PgStore implements Store {\n"
                                     "  public void put(String k) { System.out.println(k); }\n}\n",
    "src/main/java/fx/Caller.java": "package fx;\npublic class Caller {\n  private final Store store;\n"
                                    "  public Caller(Store store) { this.store = store; }\n"
                                    "  public void go() { store.put(\"x\"); }\n}\n",
    "src/main/java/fx/Counter.java": "package fx;\npublic class Counter {\n  public int count() { return 1; }\n}\n",
    "src/main/java/fx/Over.java": "package fx;\npublic class Over {\n  public void go(String s) {}\n"
                                  "  public void go(Integer i) {}\n}\n",
    "src/main/java/fx/Fan.java": "package fx;\npublic class Fan {\n  public void f(Over o, Object x) { o.go(x); }\n}\n",
    "src/main/java/fx/Sizer.java": "package fx;\npublic class Sizer {\n  public int size() { return 0; }\n}\n",
    "src/main/java/fx/Direct.java": "package fx;\npublic class Direct {\n  public int go(Sizer s) { return s.size(); }\n}\n",
    "src/test/java/fx/OtherTest.java": "package fx;\npublic class OtherTest {\n  void t() { new Counter().count(); }\n}\n",
    "a/Thing.java": "package a;\npublic class Thing {\n  public void run() {}\n}\n",
    "a/REVIEW.md": "# Review rules for a/\n- Every public method in a/ must log its arguments.\n",
}


def main():
    global PORT
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=18070)
    ap.add_argument("--with-outage", action="store_true")
    a = ap.parse_args()
    PORT = a.port
    shutil.rmtree(OUT, ignore_errors=True)
    os.makedirs(OUT)
    repo = "lp%d" % os.getpid()
    root = "/tmp/tester-live-%s" % repo
    shutil.rmtree(root, ignore_errors=True)
    os.makedirs(root)
    for rel, src in FIXTURE.items():
        write(root, rel, src)
    git(root, "init", "-q", "-b", "main")
    git(root, "add", "-A")
    git(root, "commit", "-q", "-m", "init")
    ok, idx = call("index", {"repo": repo, "root": root})
    print("index", ok, str(idx)[:120])
    pg = "%s:src/main/java/fx/PgStore.java:fx.PgStore" % repo

    # G6.1 schemas
    tools = rpc("tools/list")["result"]["tools"]
    empty = [t["name"] for t in tools if (t.get("inputSchema") or {}).get("required")
             and not (t.get("inputSchema") or {}).get("properties")]
    ai = next(t for t in tools if t["name"] == "analyze_impact")["inputSchema"].get("properties", {})
    record("G6.1", not empty and {"repo", "symbol", "depth"} <= set(ai), "required-without-properties=%s" % empty)

    # G4.1 / G4.2 via_interface
    ok, ex = call("explain_symbol", {"repo": repo, "symbol": "PgStore"})
    vi = [r for r in rows(ex) if "via_interface" in text(r)]
    record("G4.1", ok and any("Caller" in text(r) for r in vi), "via_interface rows=%d" % len(vi))
    ok, pr = call("prepare_implementation_context", {"repo": repo, "query": "PgStore"})
    vi2 = [r for r in rows(pr) if "via_interface" in text(r)]
    record("G4.2", ok and any("Caller" in text(r) for r in vi2), "via_interface rows=%d" % len(vi2))

    # G4.3 same status for an ambiguous fan-out
    statuses = []
    for tool, args in (("analyze_impact", {"repo": repo, "symbol": "go", "symbolId":
                                           "%s:src/main/java/fx/Over.java:fx.Over#go(String)" % repo}),
                       ("explain_symbol", {"repo": repo, "symbolId": "%s:src/main/java/fx/Over.java:fx.Over#go(String)" % repo}),
                       ("prepare_implementation_context", {"repo": repo, "query": "Over go String"})):
        args.pop("symbol", None)
        ok, env = call(tool, args)
        statuses.append((env or {}).get("status") if isinstance(env, dict) else None)
        statuses.append("unresolved_dynamic_edges" in text(env))
    record("G4.3", statuses[0::2] == ["partial"] * 3 and all(statuses[1::2]), statuses)

    # G5.1 one ledger row per prepare
    ok, before = call("ledger", {})
    call("prepare_implementation_context", {"repo": repo, "query": "Counter count"})
    ok, after = call("ledger", {})
    db = (after or {}).get("calls", 0) - (before or {}).get("calls", 0)
    record("G5.1", db == 1 and "prepare_implementation_context" in text(after), "ledger calls +%s" % db)

    # G16.1 / G8.1 knowledge and rules through the gateway
    ok, saved = call("save_working_document", {"documentId": repo + "-pgstore.md", "title": "PgStore notes",
                                               "content": "# PgStore\nPgStore writes keys; never call put twice.\n",
                                               "symbols": [pg]})
    ok2, prom = call("promote_document", {"documentId": repo + "-pgstore.md", "to": "approved"})
    ok, pr = call("prepare_implementation_context", {"repo": repo, "query": "PgStore"})
    lk = (field(pr, "linkedKnowledge") or {}).get("sections")
    record("G16.1", ok and bool(lk) and any(repo + "-pgstore.md" in text(k) for k in lk),
           "saved=%s promoted=%s linkedKnowledge=%s" % (ok, ok2, text(lk)[:80]))
    ok, pt = call("prepare_implementation_context", {"repo": repo, "query": "Thing run"})
    record("G8.1", ok and "a/REVIEW.md" in text(field(pt, "rules")), "rules=%s" % text(field(pt, "rules"))[:80])

    # G2.1 a same-named type of another repo is not matched
    call("save_working_document", {"documentId": repo + "-billing.md", "title": "Billing PgStore",
                                   "content": "# Billing\nbilling PgStore notes zorblax.\n",
                                   "symbols": ["billing:src/main/java/com/billing/PgStore.java:com.billing.PgStore"]})
    call("promote_document", {"documentId": repo + "-billing.md", "to": "approved"})
    ok, rc = call("resolve_context", {"repo": repo, "targetSymbols": [pg]})
    record("G2.1", ok and repo + "-billing.md" not in text(rc) and repo + "-pgstore.md" in text(rc),
           "resolve_context=%s" % text(rc)[:100])

    # G7.1 an oversized section is cut, not dropped
    big = "# Big\n" + " ".join("Sentence %d about PgStore." % i for i in range(400)) + "\n"
    call("save_working_document", {"documentId": repo + "-big.md", "title": "Big", "content": big, "symbols": [pg]})
    call("promote_document", {"documentId": repo + "-big.md", "to": "approved"})
    ok, rc = call("resolve_context", {"repo": repo, "targetSymbols": [pg], "tokenBudget": 120})
    record("G7.1", ok and '"truncated": true' in text(rc).replace('"truncated":true', '"truncated": true'),
           text(rc)[:120])

    # G1.1 rename + commit, verify_symbols is the first call
    write(root, "src/main/java/fx/Counter.java", "package fx;\npublic class Counter {\n  public int total() { return 1; }\n}\n")
    git(root, "commit", "-qam", "rename count to total")
    head = git(root, "rev-parse", "HEAD")
    old_id = "%s:src/main/java/fx/Counter.java:fx.Counter#count()" % repo
    new_id = "%s:src/main/java/fx/Counter.java:fx.Counter#total()" % repo
    ok, vs = call("verify_symbols", {"ids": [old_id, new_id]})
    ex = [s.get("exists") for s in (vs or {}).get("symbols", [])]   # same order as ids (ids come back as URIs)
    record("G1.1", ok and ex == [False, True] and (vs or {}).get("revision") == head,
           "exists=%s revision=%s head=%s" % (ex, (vs or {}).get("revision"), head[:8]))

    # G3.1 a changed method with an unrelated test edit is still untested
    write(root, "src/main/java/fx/PgStore.java", "package fx;\npublic class PgStore implements Store {\n"
          "  public void put(String k) { System.out.println(k + k); }\n}\n")
    write(root, "src/test/java/fx/OtherTest.java", "package fx;\npublic class OtherTest {\n"
          "  void t() { new Counter().total(); }\n}\n")
    ok, rv = call("review_change", {"repo": repo})
    un = [f for f in field(rv, "findings") or [] if "untested_change" in text(f) and "put" in text(f)]
    record("G3.1", ok and bool(un), "untested_change for put: %d" % len(un))
    git(root, "commit", "-qam", "put twice")

    # G9.1 PR with a never-synced base, rename size->count, caller not updated
    git(root, "checkout", "-q", "-b", "feature")
    write(root, "src/main/java/fx/Sizer.java", "package fx;\npublic class Sizer {\n  public int count() { return 0; }\n}\n")
    git(root, "commit", "-qam", "rename size to count")
    ok, prr = call("review_pull_request", {"repo": repo, "baseRef": "main"})
    cnu = [f for f in field(prr, "findings") or [] if f.get("ruleId") == "dylext.callers_not_updated"]
    cov = [c for c in field(prr, "ruleCoverage") or [] if c.get("ruleId") == "dylext.callers_not_updated"]
    ok2, evs = call("get_evidence", {"analysisId": (prr or {}).get("analysisId"),
                                     "evidenceIds": [i for f in cnu for i in f.get("evidenceIds", [])]})
    record("G9.1", ok and len(cnu) == 1 and cnu[0].get("confidence") == 0.5 and "Direct" in text(evs)
           and cov and cov[0].get("status") == "applied" and "name-based" in cov[0].get("reason", ""),
           "%s | %s" % (text(cnu)[:80], text(cov)[:80]))
    git(root, "checkout", "-q", "main")

    # G11.3 / G11.4 semantic search at the current revision
    deadline = time.time() + 120
    sem = None
    while time.time() < deadline:
        ok, sem = call("search_symbols", {"repo": repo, "query": "a counter that totals things", "mode": "semantic"})
        if ok and "semantic_partial" not in text(sem):
            break
        time.sleep(3)
    record("G11.4", ok and "Counter" in text(sem) and "semantic_unavailable" not in text(sem), text(sem)[:120])
    record("G11.3", ok and "#count()" not in text(sem), "old Counter#count() absent")

    # G11.7 Sestacon down -> lexical fallback with a limitation (optional, restarts Sestacon)
    if a.with_outage:
        here = os.path.dirname(os.path.abspath(__file__))
        ses = os.path.join(here, "..", "agents", "tester", "sestacon.sh")
        subprocess.run(["bash", ses, "down"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            ok, fb = call("search_symbols", {"repo": repo, "query": "Counter", "mode": "semantic"})
            ok2, ol = call("outline", {"repo": repo, "path": "src/main/java/fx/Counter.java"})
            record("G11.7", ok and "semantic_unavailable" in text(fb) and "Counter" in text(fb) and ok2,
                   text(fb)[:120])
        finally:
            subprocess.run(["bash", ses, "up"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    record("G12.1", True, "obsolete: vector mode removed in S5.12 (one hybrid store)")
    failed = [r for r in results if r[1] != "PASS"]
    print("SUMMARY: %d use cases, %d failing; responses in %s" % (len(results), len(failed), OUT))
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
