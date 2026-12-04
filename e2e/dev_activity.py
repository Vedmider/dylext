#!/usr/bin/env python3
"""Dylext developer-activity GAP FINDER (see docs/DEV-ACTIVITY-TEST-PLAN.md).

Drives the real Dylext MCP server (stdio) against real temporary git repos, replaying what
developers do: first contact with a downloaded repo, editing, committing, switching branches,
pulling, rebasing... Each case states the DESIRED behaviour; where Dylext falls short the case is
reported as a GAP with the observed evidence. ERROR means a harness problem, never a gap.

Needs: built jar, Postgres at DB_URL (e2e/run.sh starts a throwaway one), git. Python 3.6+ stdlib.
"""
import argparse
import io
import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import sys
import threading
import time

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace",
                              line_buffering=True)

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
JAR = os.environ.get("DYLEXT_JAR", os.path.join(ROOT, "target", "dylext-0.2.0.jar"))
DB_URL = os.environ.get("DB_URL", "jdbc:postgresql://localhost:55433/dylext")
WORK = os.environ.get("DEVACT_WORK", "/tmp/devact")
RUN = str(int(time.time()) % 100000)


# ---------------------------------------------------------------- MCP client
class Res(object):
    def __init__(self, ok, data=None, code=None, msg=None, epoch=None, cached=None):
        self.ok, self.data, self.code, self.msg, self.epoch, self.cached = \
            ok, data, code, msg, epoch, cached


class Mcp(object):
    def __init__(self, extra=None, cwd=None):
        # cap the DB pool per spawned server: the suite starts many stdio servers against one Postgres,
        # and the default HikariCP pool (10) exhausts max_connections, making late spawns fail to start.
        cmd = ["java", "-jar", JAR, "--dylext.mcp.stdio=true",
               "--spring.datasource.hikari.maximum-pool-size=3"] \
            + os.environ.get("DYLEXT_E2E_EXTRA", "").split() + list(extra or [])
        env = dict(os.environ, DB_URL=DB_URL, DB_USERNAME="dylext", DB_PASSWORD="dylext")
        self.p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.DEVNULL, encoding="utf-8", errors="replace",
                                  bufsize=1, env=env, cwd=cwd)
        self.q = queue.Queue()
        self.noise = []
        self._id = 0
        threading.Thread(target=self._pump, daemon=True).start()
        r = self.rpc("initialize", {}, timeout=120)
        if not r or "result" not in r:
            raise RuntimeError("dylext did not start")

    def _pump(self):
        for line in self.p.stdout:
            line = line.strip()
            if line:
                try:
                    self.q.put(json.loads(line))
                except ValueError:
                    self.noise.append(line[:120])
        self.q.put(None)

    def rpc(self, method, params=None, timeout=300):
        self._id += 1
        msg = {"jsonrpc": "2.0", "id": self._id, "method": method}
        if params is not None:
            msg["params"] = params
        try:
            self.p.stdin.write(json.dumps(msg) + "\n")
            self.p.stdin.flush()
            return self.q.get(timeout=timeout)
        except queue.Empty:
            return {"error": {"code": -1, "message": "TIMEOUT after %ss" % timeout}}
        except (BrokenPipeError, OSError):
            return None

    def raw(self, line, timeout=10):
        """Writes one raw line (any bytes) and returns the next response, or None when none arrives in time."""
        try:
            self.p.stdin.write(line + "\n")
            self.p.stdin.flush()
            return self.q.get(timeout=timeout)
        except queue.Empty:
            return None
        except (BrokenPipeError, OSError):
            return {"closed": True}

    def call(self, name, args=None, timeout=300):
        r = self.rpc("tools/call", {"name": name, "arguments": args or {}}, timeout)
        if r is None:
            return Res(False, msg="server closed")
        if "error" in r:
            return Res(False, code=r["error"].get("code"), msg=r["error"].get("message"),
                       data=r["error"].get("data"))
        return Res(True, data=r["result"]["content"][0]["json"], epoch=r["result"].get("epoch"),
                   cached=r["result"].get("cached"))

    def tools(self):
        return [t["name"] for t in self.rpc("tools/list", {})["result"]["tools"]]

    def close(self):
        try:
            self.p.stdin.close()
            self.p.wait(timeout=10)
        except Exception:
            self.p.kill()


# ---------------------------------------------------------------- git/repo helpers
def sh(cmd, cwd=None, check=True):
    p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    out = p.stdout.decode("utf-8", "replace")
    if check and p.returncode != 0:
        raise RuntimeError("%s failed: %s" % (" ".join(cmd), out.strip()))
    return out


class Repo(object):
    def __init__(self, path):
        self.path = path

    @classmethod
    def create(cls, name):
        path = os.path.join(WORK, name)
        shutil.rmtree(path, ignore_errors=True)
        os.makedirs(path)
        r = cls(path)
        r.git("init", "-q")
        return r

    def git(self, *args, **kw):
        base = ["git", "-C", self.path, "-c", "user.email=t@t", "-c", "user.name=t",
                "-c", "commit.gpgsign=false"]
        return sh(base + list(args), check=kw.get("check", True))

    def write(self, rel, content, binary=False):
        p = os.path.join(self.path, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "wb" if binary else "w") as f:
            f.write(content)

    def read(self, rel):
        with open(os.path.join(self.path, rel)) as f:
            return f.read()

    def commit(self, msg="c"):
        self.git("add", "-A")
        self.git("commit", "-q", "-m", msg)

    def branch(self):
        return self.git("rev-parse", "--abbrev-ref", "HEAD").strip()

    def checkout(self, *args):
        self.git("checkout", "-q", *args)


def java(pkg, cls, *methods):
    ms = methods or ("base",)
    body = "".join("  public int %s() { return 1; }\n" % m for m in ms)
    return "package %s;\npublic class %s {\n%s}\n" % (pkg, cls, body)


def add_method(r, rel, m):
    s = r.read(rel).rstrip()
    assert s.endswith("}"), rel
    r.write(rel, s[:-1] + "  public int %s() { return 9; }\n}\n" % m)


def replace_in(r, rel, a, b):
    r.write(rel, r.read(rel).replace(a, b))


def clone(src, name, extra=()):
    dst = os.path.join(WORK, name)
    shutil.rmtree(dst, ignore_errors=True)
    sh(["git", "clone", "-q"] + list(extra) + ["file://" + src.path, dst])
    return Repo(dst)


def show(res, n=160):
    if res.ok:
        s = json.dumps(res.data)
        return "ok " + (s if len(s) <= n else s[:n] + "...")
    return "ERR %s %s" % (res.code, (res.msg or "")[:n])


SIGNAL_WORDS = ("unsupported", "warn", "ignored", "noparser", "degrad", "unparsed", "failed", "error", "unreach")


def has_signal(d, words=SIGNAL_WORDS):
    """True only if a signal field is present AND non-empty/non-zero (a '0 degraded' counter is not a signal)."""
    return isinstance(d, dict) and any(w in k.lower() and bool(v) for k, v in d.items() for w in words)


def search(m, repo, q, k=50):
    r = m.call("search_symbols", {"repo": repo, "query": q, "topK": k})
    return r.data if (r.ok and isinstance(r.data, list)) else []


def names(m, repo, q):
    return [s.get("name") for s in search(m, repo, q)]


def has_exact(m, repo, name):
    """True iff a symbol named exactly `name` is indexed. search_symbols is fuzzy, so an
    absence check must test exact membership, not list non-emptiness (a near name fuzzy-matches)."""
    return name in names(m, repo, name)


def legacy_id(i):
    """repo://<repo>/<path>#<symbolPath> (contract 2, the default) -> repo:path:symbolPath."""
    if not i.startswith("repo://"):
        return i
    rest = i[len("repo://"):]
    repo, tail = rest.split("/", 1)
    path, sym = tail.split("#", 1)
    try:
        from urllib.parse import unquote
    except ImportError:
        from urllib import unquote
    return "%s:%s:%s" % (unquote(repo), unquote(path), unquote(sym))


def sids(m, repo, q):
    return [legacy_id(s.get("id", "")) for s in search(m, repo, q)]


def wc_paths(m, repo):
    r = m.call("working_changes", {"repo": repo})
    paths = [w.get("path", "") for w in r.data] if (r.ok and isinstance(r.data, list)) else None
    return paths, r


# ---------------------------------------------------------------- framework
CASES = []


class Skip(Exception):
    pass


def case(cid, title, sev, desired):
    def deco(fn):
        CASES.append({"id": cid, "title": title, "sev": sev, "desired": desired, "fn": fn})
        return fn
    return deco


class Chk(object):
    def __init__(self, desired):
        self.desired, self.passes, self.fails, self.notes = desired, 0, [], []

    def expect(self, cond, observed="", desired=None):
        if cond:
            self.passes += 1
        else:
            self.fails.append((desired or self.desired, observed))

    def note(self, text):
        self.notes.append(text)


class Ctx(object):
    def __init__(self):
        self._m = None
        self._cache = None
        self.servers = []

    @property
    def m(self):
        if self._m is None:
            self._m = self.server()
        return self._m

    def cache_server(self):
        """A single shared cache-ENABLED server reused across cache cases (each case uses its own repo,
        so cache keys never collide). Avoids spawning one server per case and exhausting DB connections."""
        if self._cache is None:
            self._cache = self.server(extra=["--dylext.cache.enabled=true"])
        return self._cache

    def server(self, extra=None, cwd=None):
        s = Mcp(extra, cwd)
        self.servers.append(s)
        return s

    def rname(self, cid):
        return "dx%s%s" % (cid.lower(), RUN)

    def close_all(self):
        for s in self.servers:
            s.close()


def seeded(ctx, cid, server=None, n=5):
    """A committed repo of n small Java files, indexed, with the sync cursor set by a first read."""
    m = server or ctx.m
    name = ctx.rname(cid)
    r = Repo.create(name)
    for i in range(1, n + 1):
        r.write("F%d.java" % i, java("p", "F%d" % i, "base"))
    r.commit("baseline")
    m.call("index", {"repo": name, "root": r.path})
    m.call("search_symbols", {"repo": name, "query": "base"})
    return name, r


# ================================================================ O: first contact
@case("O01", "search on a never-indexed repo", "H",
      "actionable -32602 'repo not indexed ... call index', never a silent empty result")
def o01(ctx, c):
    r = ctx.m.call("search_symbols", {"repo": ctx.rname("o01ghost"), "query": "anything"})
    c.expect((not r.ok) and r.code == -32602 and "index" in (r.msg or "").lower(), show(r))


@case("O02", "outline on a never-indexed repo", "H",
      "actionable -32602 'repo not indexed ... call index', never a silent empty result")
def o02(ctx, c):
    r = ctx.m.call("outline", {"repo": ctx.rname("o02ghost"), "path": "F1.java"})
    c.expect((not r.ok) and r.code == -32602 and "index" in (r.msg or "").lower(), show(r))


@case("O03", "federation tools (answer/explain/recall) are gone after the two-app split", "M",
      "Dylext is code-only; answer/explain/recall/summary are not advertised")
def o03(ctx, c):
    # Two-app refactor: federation tools (answer/explain/recall) were removed from Dylext.
    names = ctx.m.tools()
    gone = [t for t in ("answer", "explain", "recall", "summary") if t in names]
    c.expect(not gone, "removed federation tools still advertised: %s" % gone)


@case("O04", "index a fresh clone, then index again", "-", "correct counts; 2nd run skips unchanged")
def o04(ctx, c):
    name = ctx.rname("o04")
    r = Repo.create(name)
    for i in range(1, 6):
        r.write("F%d.java" % i, java("p", "F%d" % i))
    r.commit("init")
    a = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(a.ok and a.data["filesScanned"] == 5 and a.data["symbols"] >= 5, show(a))
    b = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(b.ok and b.data["filesSkipped"] == 5, show(b))


@case("O05", "repo with only unsupported languages (.ts/.rs/.md)", "M",
      "index response says files were ignored for unsupported language, not a silent 0/0")
def o05(ctx, c):
    name = ctx.rname("o05")
    r = Repo.create(name)
    r.write("a.ts", "export const x = 1;\n")
    r.write("lib.rs", "fn main() {}\n")
    r.write("README.md", "# hi\n")
    r.commit("init")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and has_signal(res.data), show(res))


# ================================================================ EP: epoch / snapshot (Phase 2)
@case("EP01", "every repo-scoped read carries its committed epoch", "M",
      "result.epoch = {provider:dylext, repo, commit=indexed cursor, dirty:false} for a committed read")
def ep01(ctx, c):
    name, r = seeded(ctx, "ep01")
    rc = ctx.m.call("recent_changes", {"repo": name})
    e = rc.epoch or {}
    c.expect(e.get("provider") == "dylext" and e.get("repo") == name
             and bool(e.get("commit")) and e.get("dirty") is False, show(rc) + " epoch=%s" % e)


@case("EP02", "working_changes is tagged epoch=dirty (never cacheable)", "M",
      "result.epoch.dirty == true for the live working-tree read")
def ep02(ctx, c):
    name, r = seeded(ctx, "ep02")
    wc = ctx.m.call("working_changes", {"repo": name})
    e = wc.epoch or {}
    c.expect(e.get("dirty") is True and bool(e.get("commit")), "epoch=%s" % e)


@case("EP03", "symbolId tools derive the epoch from the id prefix; non-repo tools omit it", "L",
      "impact_of carries the repo epoch; ledger carries no epoch")
def ep03(ctx, c):
    name, r = seeded(ctx, "ep03")
    sid = sids(ctx.m, name, "base")
    if sid:
        imp = ctx.m.call("impact_of", {"symbolId": sid[0]})
        c.expect((imp.epoch or {}).get("repo") == name, "epoch=%s" % imp.epoch)
    led = ctx.m.call("ledger", {})
    c.expect(led.epoch is None, "ledger epoch=%s" % led.epoch)


# ================================================================ CA: response cache (Phase 3)
@case("CA01", "a repeated deterministic read is served from cache (cached=true), same result", "M",
      "2nd identical search_symbols on an unchanged repo is cached and byte-identical")
def ca01(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca01", server=srv)
    a = srv.call("search_symbols", {"repo": name, "query": "F3"})   # seeded warms "base"; F3 is a cold key
    b = srv.call("search_symbols", {"repo": name, "query": "F3"})
    c.expect(a.cached is False and b.cached is True, "first.cached=%s second.cached=%s" % (a.cached, b.cached))
    c.expect(a.data == b.data, "cached result differs from fresh result")


@case("CA02", "a new commit (epoch bump) busts the cache", "M",
      "after a commit moves HEAD, the same read recomputes (cached=false)")
def ca02(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca02", server=srv)
    srv.call("search_symbols", {"repo": name, "query": "base"})           # warm
    warm = srv.call("search_symbols", {"repo": name, "query": "base"})
    add_method(r, "F1.java", "ca02New")
    r.commit("bump")
    after = srv.call("search_symbols", {"repo": name, "query": "base"})   # read auto-syncs -> new epoch
    c.expect(warm.cached is True and after.cached is False,
             "warm.cached=%s afterBump.cached=%s" % (warm.cached, after.cached))


@case("CA03", "dirty working_changes is never cached; cache off by default emits no flag", "M",
      "working_changes carries no cached flag; default server does not cache")
def ca03(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca03", server=srv)
    r.write("F1.java", java("p", "F1", "base") + "// edit\n")
    w1 = srv.call("working_changes", {"repo": name})
    w2 = srv.call("working_changes", {"repo": name})
    c.expect(w1.cached is None and w2.cached is None, "working_changes cached flags: %s %s" % (w1.cached, w2.cached))
    name2, _ = seeded(ctx, "ca03def")                                     # default server: cache disabled
    d2 = ctx.m.call("search_symbols", {"repo": name2, "query": "base"})
    c.expect(d2.cached is None, "default-server cached flag should be absent, got %s" % d2.cached)


# ================================================================ LT: capability tiers (Phase 4b)
@case("LT01", "languages report an honest capability tier", "L",
      "each language entry carries a tier; java is T3 (typed overload resolution)")
def lt01(ctx, c):
    langs = ctx.m.call("languages", {})
    rows = langs.data if isinstance(langs.data, list) else []
    c.expect(bool(rows) and all("tier" in r for r in rows), "a language row lacks a tier: %s" % rows)
    java_ = [r for r in rows if r.get("language") == "java"]
    c.expect(bool(java_) and java_[0].get("tier") == "T3", "java tier=%s" % (java_[0].get("tier") if java_ else None))


# ================================================================ SG: runtime signals (Phase 4c)
@case("SG01", "runtime signals reorder impact_of callers (hot & untested first) and expose weight", "M",
      "after ingest_signals, impact_of callers are ranked by weight with a signalRanking")
def sg01(ctx, c):
    name = ctx.rname("sg01")
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    r.write("CallerA.java", "package p;\npublic class CallerA { public void a(){ new Target().hot(); } }\n")
    r.write("CallerB.java", "package p;\npublic class CallerB { public void b(){ new Target().hot(); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    c.expect(bool(tgt), "no Target#hot symbol")
    if not tgt:
        return
    before = ctx.m.call("impact_of", {"symbolId": tgt[0]})
    callers = before.data.get("callers", []) if isinstance(before.data, dict) else []
    c.expect(len(callers) == 2, "expected 2 callers, got %s" % callers)
    if len(callers) != 2:
        return
    hot = [x for x in callers if "CallerB" in x][0]
    cold = [x for x in callers if "CallerA" in x][0]
    ctx.m.call("ingest_signals", {"repo": name, "signals": [
        {"symbolId": hot, "coverage": 0.0, "callFrequency": 100},     # untested & hot -> ranks first
        {"symbolId": cold, "coverage": 1.0, "callFrequency": 100}]})  # fully covered -> weight 0
    after = ctx.m.call("impact_of", {"symbolId": tgt[0]})
    ac = after.data.get("callers", []) if isinstance(after.data, dict) else []
    ranking = after.data.get("signalRanking", []) if isinstance(after.data, dict) else []
    c.expect(bool(ac) and ac[0] == hot, "hot caller should rank first: %s" % ac)
    c.expect(len(ranking) == 2 and ranking[0]["id"] == hot and ranking[0]["weight"] > ranking[1]["weight"],
             "signalRanking missing/incorrect: %s" % ranking)


# ---- epoch: edge/consistency cases -------------------------------------------------------------
@case("EP04", "the epoch is consistent across tools for the same repo at the same commit", "M",
      "outline, search_symbols and get_digest all report the same {provider, commit, dirty:false}")
def ep04(ctx, c):
    name, r = seeded(ctx, "ep04")
    o = ctx.m.call("outline", {"repo": name, "path": "F1.java"})
    s = ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    sid = sids(ctx.m, name, "base")
    g = ctx.m.call("get_digest", {"symbolId": sid[0]}) if sid else None
    eps = [x.epoch for x in (o, s, g) if x is not None]
    first = eps[0] or {}
    c.expect(all(e == first for e in eps) and first.get("dirty") is False and bool(first.get("commit")),
             "epochs differ across tools: %s" % eps)


@case("EP05", "a commit moves the epoch commit; a symbolId tool sees the same new commit", "M",
      "after a commit, recent_changes and get_digest report the new HEAD, not the old one")
def ep05(ctx, c):
    name, r = seeded(ctx, "ep05")
    before = ctx.m.call("recent_changes", {"repo": name}).epoch or {}
    add_method(r, "F1.java", "ep05New")
    r.commit("move head")
    after = ctx.m.call("recent_changes", {"repo": name}).epoch or {}
    sid = sids(ctx.m, name, "ep05New")
    gep = (ctx.m.call("get_digest", {"symbolId": sid[0]}).epoch or {}) if sid else {}
    c.expect(before.get("commit") and after.get("commit") and before["commit"] != after["commit"],
             "commit did not move epoch: %s -> %s" % (before.get("commit"), after.get("commit")))
    c.expect(gep.get("commit") == after.get("commit"),
             "symbolId epoch %s != repo epoch %s" % (gep.get("commit"), after.get("commit")))


# ---- cache: edge/consistency cases -------------------------------------------------------------
@case("CA05", "distinct arguments get distinct cache entries (no key collision)", "M",
      "caching query F2 does not serve F2's result for query F3")
def ca05(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca05", server=srv)
    f2a = srv.call("search_symbols", {"repo": name, "query": "F2"})
    f2b = srv.call("search_symbols", {"repo": name, "query": "F2"})
    f3a = srv.call("search_symbols", {"repo": name, "query": "F3"})
    c.expect(f2a.cached is False and f2b.cached is True, "F2 miss/hit: %s/%s" % (f2a.cached, f2b.cached))
    c.expect(f3a.cached is False, "a never-seen query F3 must miss, got cached=%s" % f3a.cached)
    c.expect(f2a.data != f3a.data or f2a.data == [] , "F2 and F3 returned the same payload (key collision)")


@case("CA06", "get_digest is cached and the cached payload equals the fresh one", "M",
      "a structural read (get_digest) caches and returns byte-identical content")
def ca06(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca06", server=srv)
    sid = sids(srv, name, "base")
    c.expect(bool(sid), "no symbol to digest")
    if not sid:
        return
    a = srv.call("get_digest", {"symbolId": sid[0]})
    b = srv.call("get_digest", {"symbolId": sid[0]})
    c.expect(a.cached is False and b.cached is True, "get_digest miss/hit: %s/%s" % (a.cached, b.cached))
    c.expect(a.data == b.data, "cached digest differs from fresh")


@case("CA07", "a commit busts the cache AND the recomputed read is fresh (no stale hit)", "H",
      "after adding a method and committing, a cache-enabled outline shows it and is not a stale hit")
def ca07(ctx, c):
    srv = ctx.cache_server()
    name, r = seeded(ctx, "ca07", server=srv)
    srv.call("outline", {"repo": name, "path": "F1.java"})            # warm
    warm = srv.call("outline", {"repo": name, "path": "F1.java"})
    add_method(r, "F1.java", "ca07New")
    r.commit("add method")
    after = srv.call("outline", {"repo": name, "path": "F1.java"})
    names_after = [s.get("name") for s in (after.data if isinstance(after.data, list) else [])]
    c.expect(warm.cached is True, "second identical outline should be a hit, got %s" % warm.cached)
    c.expect(after.cached is False, "after a commit the outline must recompute, got cached=%s" % after.cached)
    c.expect("ca07New" in names_after, "recomputed outline is stale, missing ca07New: %s" % names_after)


# ---- tiers -------------------------------------------------------------------------------------
@case("LT02", "impact_of on a T3 (java) symbol carries no capabilityNote (byte-identical)", "L",
      "a T2+ language never gets the tier-limited note")
def lt02(ctx, c):
    name, r = seeded(ctx, "lt02")
    sid = sids(ctx.m, name, "base")
    if not sid:
        c.expect(False, "no symbol")
        return
    imp = ctx.m.call("impact_of", {"symbolId": sid[0]})
    has_note = isinstance(imp.data, dict) and "capabilityNote" in imp.data
    c.expect(not has_note, "java impact_of should have no capabilityNote: %s" % imp.data)


# ---- signals -----------------------------------------------------------------------------------
def _caller_repo(ctx, cid):
    name = ctx.rname(cid)
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    r.write("CallerA.java", "package p;\npublic class CallerA { public void a(){ new Target().hot(); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    return name, r


@case("SG02", "with no signals, impact_of has no signalRanking (byte-identical to pre-4c)", "M",
      "the signalRanking field is absent until signals are ingested")
def sg02(ctx, c):
    name, r = _caller_repo(ctx, "sg02")
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    if not tgt:
        c.expect(False, "no Target#hot")
        return
    imp = ctx.m.call("impact_of", {"symbolId": tgt[0]})
    c.expect(isinstance(imp.data, dict) and "signalRanking" not in imp.data,
             "signalRanking must be absent with no signals: %s" % imp.data)


@case("SG03", "re-ingesting a symbol's signal updates its weight (upsert, no duplicate)", "M",
      "the second ingest replaces the weight; callers are not duplicated")
def sg03(ctx, c):
    name, r = _caller_repo(ctx, "sg03")
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    caller = [x for x in ctx.m.call("impact_of", {"symbolId": tgt[0]}).data.get("callers", [])] if tgt else []
    if not caller:
        c.expect(False, "no caller")
        return
    cid = caller[0]
    ctx.m.call("ingest_signals", {"repo": name, "signals": [{"symbolId": cid, "coverage": 0.0, "callFrequency": 10}]})
    ctx.m.call("ingest_signals", {"repo": name, "signals": [{"symbolId": cid, "coverage": 0.0, "callFrequency": 20}]})
    imp = ctx.m.call("impact_of", {"symbolId": tgt[0]})
    ranking = imp.data.get("signalRanking", [])
    c.expect(len(imp.data.get("callers", [])) == 1, "caller list duplicated: %s" % imp.data.get("callers"))
    c.expect(len(ranking) == 1 and ranking[0]["weight"] == 20.0,
             "weight not upserted to 20: %s" % ranking)


@case("SG04", "ingest_signals validates its input (-32602, never a 5xx)", "M",
      "missing repo, empty signals, and a signal without symbolId are all invalid params")
def sg04(ctx, c):
    bad = [
        {"signals": [{"symbolId": "x:F.java:C#m", "coverage": 0, "callFrequency": 1}]},   # no repo
        {"repo": "r", "signals": []},                                                     # empty
        {"repo": "r", "signals": [{"coverage": 0, "callFrequency": 1}]},                  # no symbolId
    ]
    for args in bad:
        r = ctx.m.call("ingest_signals", args)
        c.expect((not r.ok) and r.code == -32602, "expected -32602 for %s, got ok=%s code=%s" % (args, r.ok, r.code))


@case("SG05", "out-of-range coverage is clamped so weight stays sane (never negative)", "L",
      "coverage 2.0 clamps to 1.0 -> weight 0; weight is never negative")
def sg05(ctx, c):
    name, r = _caller_repo(ctx, "sg05")
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    caller = ctx.m.call("impact_of", {"symbolId": tgt[0]}).data.get("callers", []) if tgt else []
    if not caller:
        c.expect(False, "no caller")
        return
    ctx.m.call("ingest_signals", {"repo": name,
               "signals": [{"symbolId": caller[0], "coverage": 2.0, "callFrequency": 50}]})
    ranking = ctx.m.call("impact_of", {"symbolId": tgt[0]}).data.get("signalRanking", [])
    c.expect(len(ranking) == 1 and ranking[0]["weight"] == 0.0,
             "coverage>1 should clamp weight to 0: %s" % ranking)


@case("SG06", "impact_of reflects a caller added by a later commit (freshness, not stale edges)", "H",
      "after committing a new caller, impact_of lists it without an explicit sync")
def sg06(ctx, c):
    name, r = _caller_repo(ctx, "sg06")
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    if not tgt:
        c.expect(False, "no Target#hot")
        return
    before = ctx.m.call("impact_of", {"symbolId": tgt[0]}).data.get("callers", [])
    r.write("CallerB.java", "package p;\npublic class CallerB { public void b(){ new Target().hot(); } }\n")
    r.commit("add caller B")
    after = ctx.m.call("impact_of", {"symbolId": tgt[0]}).data.get("callers", [])
    c.expect(len(before) == 1, "expected 1 caller before, got %s" % before)
    c.expect(len(after) == 2 and any("CallerB" in x for x in after),
             "impact_of did not pick up the new committed caller (stale edges): %s" % after)


@case("SG08", "ingest_signals invalidates the cache (no stale impact_of when cache is on)", "H",
      "with cache enabled, impact_of reflects freshly ingested signals without needing a commit (F-017)")
def sg08(ctx, c):
    srv = ctx.cache_server()
    name = ctx.rname("sg08")
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    r.write("CallerA.java", "package p;\npublic class CallerA { public void a(){ new Target().hot(); } }\n")
    r.commit("init")
    srv.call("index", {"repo": name, "root": r.path})
    tgt = [s for s in sids(srv, name, "hot") if "Target#hot" in s]
    if not tgt:
        c.expect(False, "no Target#hot")
        return
    warm = srv.call("impact_of", {"symbolId": tgt[0]})        # cache it, no signals yet
    caller = warm.data.get("callers", []) if isinstance(warm.data, dict) else []
    c.expect(warm.cached is False and "signalRanking" not in warm.data, "warmup unexpected: %s" % warm.data)
    if not caller:
        c.expect(False, "no caller")
        return
    srv.call("ingest_signals", {"repo": name,
             "signals": [{"symbolId": caller[0], "coverage": 0.0, "callFrequency": 7}]})
    after = srv.call("impact_of", {"symbolId": tgt[0]})
    rank = after.data.get("signalRanking") if isinstance(after.data, dict) else None
    c.expect(after.cached is False, "impact_of should recompute after ingest, cached=%s" % after.cached)
    c.expect(bool(rank) and rank[0]["weight"] == 7.0,
             "ranking not reflected after ingest (stale cache, F-017): %s" % rank)


# ================================================================ CM: cache x freshness interaction matrix
# Review lesson (F-017/F-018): the suite tested tools once, cache-off, rarely re-reading the SAME tool
# after a state change. These assert every at-risk cacheable read is fresh after a change under cache-ON.
@case("CM01", "repo_overview is fresh after a commit (no stale counts; F-018)", "M",
      "repo_overview as the ONLY reader reflects a newly committed file")
def cm01(ctx, c):
    name = ctx.rname("cm01")
    r = Repo.create(name)
    r.write("A.java", java("p", "A", "m"))
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    before = ctx.m.call("repo_overview", {"repo": name}).data.get("files")
    r.write("B.java", java("p", "B", "n"))
    r.commit("add B")
    after = ctx.m.call("repo_overview", {"repo": name}).data.get("files")
    c.expect(before == 1 and after == 2, "repo_overview stale (no freshness): files %s -> %s" % (before, after))


@case("CM02", "cache-on: impact_of busts on commit and lists the new caller (not a stale hit)", "H",
      "a cached impact_of reflects a caller added by a later commit")
def cm02(ctx, c):
    srv = ctx.cache_server()
    name = ctx.rname("cm02")
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    r.write("CallerA.java", "package p;\npublic class CallerA { public void a(){ new Target().hot(); } }\n")
    r.commit("init")
    srv.call("index", {"repo": name, "root": r.path})
    tgt = [s for s in sids(srv, name, "hot") if "Target#hot" in s]
    if not tgt:
        c.expect(False, "no target")
        return
    srv.call("impact_of", {"symbolId": tgt[0]})                # warm
    warm = srv.call("impact_of", {"symbolId": tgt[0]})
    r.write("CallerB.java", "package p;\npublic class CallerB { public void b(){ new Target().hot(); } }\n")
    r.commit("add caller B")
    after = srv.call("impact_of", {"symbolId": tgt[0]})
    ac = after.data.get("callers", []) if isinstance(after.data, dict) else []
    c.expect(warm.cached is True, "warm should hit: %s" % warm.cached)
    c.expect(after.cached is False and len(ac) == 2 and any("CallerB" in x for x in ac),
             "impact_of stale hit after commit: cached=%s callers=%s" % (after.cached, ac))


@case("CM03", "cache-on: expand busts on commit and returns the new body (not a stale hit)", "H",
      "a cached expand reflects an edited+committed method body")
def cm03(ctx, c):
    srv = ctx.cache_server()
    name = ctx.rname("cm03")
    r = Repo.create(name)
    r.write("A.java", "package p;\npublic class A { public void m(){ int x = 1; } }\n")
    r.commit("init")
    srv.call("index", {"repo": name, "root": r.path})
    sid = [s for s in sids(srv, name, "m") if "A#m" in s]
    if not sid:
        c.expect(False, "no symbol")
        return
    srv.call("expand", {"symbolId": sid[0]})                   # warm
    warm = srv.call("expand", {"symbolId": sid[0]})
    r.write("A.java", "package p;\npublic class A { public void m(){ int y = 99; } }\n")
    r.commit("edit body")
    after = srv.call("expand", {"symbolId": sid[0]})
    src = after.data.get("source", "") if isinstance(after.data, dict) else ""
    c.expect(warm.cached is True, "warm should hit: %s" % warm.cached)
    c.expect(after.cached is False and "99" in src,
             "expand stale hit after commit: cached=%s src=%s" % (after.cached, src))


# ================================================================ IL: impact_of large-dataset handling (top-N cap)
@case("IL01", "impact_of limit caps callers to top-N and flags truncation (large blast radius)", "M",
      "limit returns N callers with truncated=true and totalCallers = the full count")
def il01(ctx, c):
    name = ctx.rname("il01")
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    for nm in ("A", "B", "C"):
        r.write("Caller%s.java" % nm,
                "package p;\npublic class Caller%s { public void m(){ new Target().hot(); } }\n" % nm)
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s]
    if not tgt:
        c.expect(False, "no target")
        return
    full = ctx.m.call("impact_of", {"symbolId": tgt[0]}).data
    capped = ctx.m.call("impact_of", {"symbolId": tgt[0], "limit": 2}).data
    c.expect(isinstance(full, dict) and len(full.get("callers", [])) == 3, "expected 3 callers: %s" % full)
    c.expect(isinstance(capped, dict) and len(capped.get("callers", [])) == 2
             and capped.get("truncated") is True and capped.get("totalCallers") == 3,
             "limit not applied / truncation not flagged: %s" % capped)


@case("O06", "mixed repo, Python parser not configured", "H",
      "index reports files skipped for lack of a parser (python files must not vanish silently)")
def o06(ctx, c):
    name = ctx.rname("o06")
    r = Repo.create(name)
    r.write("A.java", java("p", "A"))
    r.write("B.java", java("p", "B"))
    for i in range(1, 4):
        r.write("mod%d.py" % i, "def py_func_%d():\n    return %d\n" % (i, i))
    r.commit("init")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and has_signal(res.data), show(res))


@case("O07", "Python parser configured but its sidecar is down", "H",
      "index reports parserUnreachable/degraded files (distinct from normally indexed) when the sidecar is down")
def o07(ctx, c):
    srv = ctx.server(extra=["--dylext.parsers.python=http://127.0.0.1:1"])
    name = ctx.rname("o07")
    r = Repo.create(name)
    for i in range(1, 4):
        r.write("mod%d.py" % i, "def pyfunc_%d():\n    return %d\n" % (i, i))
    r.commit("init")
    res = srv.call("index", {"repo": name, "root": r.path})
    found = names(srv, name, "pyfunc_1")
    c.note("observed: %s ; search pyfunc_1 -> %s" % (show(res), found))
    c.expect(res.ok and has_signal(res.data), show(res))


@case("O08", "which repos are indexed / which languages work?", "M",
      "a tool to list indexed repos and a way to learn supported languages")
def o08(ctx, c):
    tools = ctx.m.tools()
    c.note("tools: %s" % ", ".join(tools))
    c.expect(any(("repo" in t and "list" in t) or t in ("repos", "list_repos") for t in tools),
             "no repo-listing tool", "a tool listing indexed repos")
    c.expect(any(w in t for t in tools for w in ("language", "capabilit", "status", "health")),
             "no language/capability/status tool", "a tool exposing supported languages / status")


@case("O09", "what is in this repo? (no file known yet)", "M",
      "a repo overview/map tool, or outline of '.' returns something")
def o09(ctx, c):
    name, r = seeded(ctx, "o09")
    tools = ctx.m.tools()
    o = ctx.m.call("outline", {"repo": name, "path": "."})
    has_tool = any(w in t for t in tools for w in ("overview", "tree", "map", "structure", "files"))
    c.expect(has_tool or (o.ok and bool(o.data)), "outline('.') -> %s ; overview tool: %s" % (show(o), has_tool))


@case("O10", "find the entry point (main)", "-", "found with its file location")
def o10(ctx, c):
    name = ctx.rname("o10")
    r = Repo.create(name)
    r.write("app/Main.java", "package app;\npublic class Main {\n"
            "  public static void main(String[] args) { }\n}\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    hits = search(ctx.m, name, "main")
    c.expect(any(h.get("name") == "main" and "Main.java" in h.get("id", "") for h in hits),
             "hits=%s" % [h.get("id") for h in hits])


@case("O11", "downloaded as a ZIP (no .git)", "M",
      "index works; git tools answer gracefully (ok/empty or -32602), not an internal -32603")
def o11(ctx, c):
    src = Repo.create(ctx.rname("o11src"))
    for i in range(1, 4):
        src.write("F%d.java" % i, java("p", "F%d" % i))
    src.commit("init")
    dst = os.path.join(WORK, ctx.rname("o11zip"))
    shutil.rmtree(dst, ignore_errors=True)
    shutil.copytree(src.path, dst, ignore=shutil.ignore_patterns(".git"))
    name = ctx.rname("o11")
    idx = ctx.m.call("index", {"repo": name, "root": dst})
    c.expect(idx.ok and idx.data["symbols"] > 0, show(idx), "index works on a non-git directory")
    wc = ctx.m.call("working_changes", {"repo": name})
    rc = ctx.m.call("recent_changes", {"repo": name})
    c.expect(wc.ok or wc.code == -32602, "working_changes: " + show(wc))
    c.expect(rc.ok or rc.code == -32602, "recent_changes: " + show(rc))


@case("O12", "shallow clone (--depth 1), later pulls", "-", "history works; pull re-syncs")
def o12(ctx, c):
    src = Repo.create(ctx.rname("o12src"))
    src.write("F1.java", java("p", "F1"))
    src.commit("c1")
    add_method(src, "F1.java", "m2")
    src.commit("c2")
    dst = clone(src, ctx.rname("o12dst"), ("--depth", "1"))
    name = ctx.rname("o12")
    ctx.m.call("index", {"repo": name, "root": dst.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    rc = ctx.m.call("recent_changes", {"repo": name, "limit": 5})
    c.expect(rc.ok and len(rc.data) >= 1, "recent_changes: " + show(rc))
    src.write("F2.java", java("p", "F2", "shallowNew"))
    src.commit("c3")
    dst.git("pull", "-q", "--no-rebase")
    c.expect("shallowNew" in names(ctx.m, name, "shallowNew"), "after pull in shallow clone")


@case("O13", "indexes only the src/ folder of a git repo", "M",
      "git tools still work (git root found upward from the indexed folder)")
def o13(ctx, c):
    name = ctx.rname("o13")
    r = Repo.create(name)
    r.write("src/F1.java", java("p", "F1"))
    r.write("docs/readme.md", "# docs\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": os.path.join(r.path, "src")})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    add_method(r, "src/F1.java", "o13Edit")
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and any(p.endswith("F1.java") for p in paths), "working_changes: " + show(res))


@case("O14", "relative root path", "L", "rejected with a clear -32602 (client cannot know the server cwd)")
def o14(ctx, c):
    srv = ctx.server(cwd=WORK)
    rel = "rel%s" % RUN
    r = Repo.create(rel)
    r.write("F1.java", java("p", "F1"))
    r.commit("init")
    res = srv.call("index", {"repo": ctx.rname("o14"), "root": rel})
    c.expect((not res.ok) and res.code == -32602, show(res))


@case("O15", "typo: root directory does not exist", "M", "-32602 with a clear message")
def o15(ctx, c):
    res = ctx.m.call("index", {"repo": ctx.rname("o15"), "root": os.path.join(WORK, "no-such-dir-xyz")})
    c.expect((not res.ok) and res.code == -32602, show(res))


@case("O16", "root points at a file", "L", "-32602 with a clear message")
def o16(ctx, c):
    r = Repo.create(ctx.rname("o16src"))
    r.write("F1.java", java("p", "F1"))
    r.commit("init")
    res = ctx.m.call("index", {"repo": ctx.rname("o16"), "root": os.path.join(r.path, "F1.java")})
    c.expect((not res.ok) and res.code == -32602, show(res))


@case("O17", "re-uses a repo name for a different checkout", "M",
      "rejected/warned, or the old checkout's symbols are purged — no orphans")
def o17(ctx, c):
    name = ctx.rname("o17")
    a, b = Repo.create(name + "a"), Repo.create(name + "b")
    a.write("OnlyA.java", java("p", "OnlyA", "onlyAsym"))
    a.commit("a")
    b.write("OnlyB.java", java("p", "OnlyB", "onlyBsym"))
    b.commit("b")
    ctx.m.call("index", {"repo": name, "root": a.path})
    rb = ctx.m.call("index", {"repo": name, "root": b.path})
    stale = has_exact(ctx.m, name, "onlyAsym")
    c.expect((not rb.ok) or has_signal(rb.data) or not stale,
             "second index: %s ; stale symbol from first checkout still found: %s" % (show(rb), stale))


@case("O18", "first index of a large repo", "M",
      "returns within a client timeout, or reports progress/async (projected 20k files <= 120 s)")
def o18(ctx, c):
    n = 1500
    name = ctx.rname("o18")
    r = Repo.create(name)
    for i in range(n):
        r.write("pkg%d/C%d.java" % (i % 30, i), java("pkg%d" % (i % 30), "C%d" % i, "a", "b", "c"))
    r.commit("big")
    t0 = time.time()
    res = ctx.m.call("index", {"repo": name, "root": r.path}, timeout=900)
    dt = time.time() - t0
    rate = n / dt if dt > 0 else 0
    projected = 20000 / rate if rate else 9999
    c.note("%d files in %.1fs = %.0f files/s ; 20k files would take ~%.0fs" % (n, dt, rate, projected))
    c.expect(res.ok and projected <= 120, "projected %.0fs for 20k files; blocking call, no progress" % projected)


@case("O20", "indexes only src/, then commits a new method", "H",
      "freshness re-sync still works: the new symbol is searchable after the commit")
def o20(ctx, c):
    name = ctx.rname("o20")
    r = Repo.create(name)
    r.write("src/F1.java", java("p", "F1"))
    r.write("docs/readme.md", "# docs\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": os.path.join(r.path, "src")})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    add_method(r, "src/F1.java", "o20New")
    r.commit("add method")
    c.expect(bool(names(ctx.m, name, "o20New")), "o20New not searchable after commit (index never re-synced)")


# ================================================================ B: branches & pull
@case("B01", "switch feature <-> main repeatedly", "H",
      "index follows HEAD correctly in both directions, every time")
def b01(ctx, c):
    name, r = seeded(ctx, "b01")
    b0 = r.branch()
    r.checkout("-b", "feat")
    add_method(r, "F1.java", "featMod")
    r.write("Feat.java", java("p", "Feat", "featNew"))
    r.git("rm", "-q", "F5.java")
    r.commit("feat")
    for rnd in range(1, 4):
        on_feat = names(ctx.m, name, "featNew") and names(ctx.m, name, "featMod")
        no_f5 = not any("F5.java" in i for i in sids(ctx.m, name, "base"))
        c.expect(on_feat and no_f5, "round %d on feat: featNew+featMod=%s F5 gone=%s" % (rnd, bool(on_feat), no_f5))
        r.checkout(b0)
        gone = not has_exact(ctx.m, name, "featNew") and not has_exact(ctx.m, name, "featMod")
        f5_back = any("F5.java" in i for i in sids(ctx.m, name, "base"))
        c.expect(gone and f5_back, "round %d on %s: feature symbols gone=%s F5 back=%s" % (rnd, b0, gone, f5_back))
        r.checkout("feat")


@case("B02", "git pull fast-forward on the current branch", "H", "new upstream symbols searchable on next read")
def b02(ctx, c):
    src = Repo.create(ctx.rname("b02src"))
    for i in range(1, 4):
        src.write("F%d.java" % i, java("p", "F%d" % i))
    src.commit("init")
    dst = clone(src, ctx.rname("b02dst"))
    name = ctx.rname("b02")
    ctx.m.call("index", {"repo": name, "root": dst.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    src.write("Pulled.java", java("p", "Pulled", "pulledSym"))
    src.commit("up")
    dst.git("pull", "-q", "--no-rebase")
    c.expect("pulledSym" in names(ctx.m, name, "pulledSym"), "after pull")


def _divergent(ctx, cid, pull_args):
    src = Repo.create(ctx.rname(cid + "src"))
    for i in range(1, 4):
        src.write("F%d.java" % i, java("p", "F%d" % i))
    src.commit("init")
    dst = clone(src, ctx.rname(cid + "dst"))
    name = ctx.rname(cid)
    ctx.m.call("index", {"repo": name, "root": dst.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    add_method(dst, "F1.java", "localSym")
    dst.commit("local")
    add_method(src, "F2.java", "remoteSym")
    src.commit("remote")
    dst.git(*pull_args)
    return name


@case("B03", "git pull with divergent commits (merge commit)", "M", "both local and upstream symbols present")
def b03(ctx, c):
    name = _divergent(ctx, "b03", ("pull", "-q", "--no-rebase", "--no-edit"))
    c.expect(names(ctx.m, name, "localSym") and names(ctx.m, name, "remoteSym"),
             "local=%s remote=%s" % (names(ctx.m, name, "localSym"), names(ctx.m, name, "remoteSym")))


@case("B04", "git pull --rebase with local commits", "M", "both present, nothing stale")
def b04(ctx, c):
    name = _divergent(ctx, "b04", ("pull", "-q", "--rebase"))
    c.expect(names(ctx.m, name, "localSym") and names(ctx.m, name, "remoteSym"),
             "local=%s remote=%s" % (names(ctx.m, name, "localSym"), names(ctx.m, name, "remoteSym")))


@case("B05", "switch to another branch, then pull there", "M", "index reflects that branch's pulled state")
def b05(ctx, c):
    src = Repo.create(ctx.rname("b05src"))
    for i in range(1, 4):
        src.write("F%d.java" % i, java("p", "F%d" % i))
    src.commit("init")
    b0 = src.branch()
    src.checkout("-b", "feat")
    src.write("Feat.java", java("p", "Feat", "featA"))
    src.commit("featA")
    src.checkout(b0)
    dst = clone(src, ctx.rname("b05dst"))
    name = ctx.rname("b05")
    ctx.m.call("index", {"repo": name, "root": dst.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    dst.checkout("feat")
    src.checkout("feat")
    add_method(src, "Feat.java", "featB")
    src.commit("featB")
    src.checkout(b0)
    dst.git("pull", "-q", "--no-rebase")
    c.expect(names(ctx.m, name, "featA") and names(ctx.m, name, "featB"),
             "featA=%s featB=%s" % (names(ctx.m, name, "featA"), names(ctx.m, name, "featB")))


@case("B06", "pull brings upstream deletes and renames", "M",
      "deleted symbols gone, renamed file indexed under its new path")
def b06(ctx, c):
    src = Repo.create(ctx.rname("b06src"))
    for i in range(1, 6):
        src.write("F%d.java" % i, java("p", "F%d" % i))
    src.commit("init")
    dst = clone(src, ctx.rname("b06dst"))
    name = ctx.rname("b06")
    ctx.m.call("index", {"repo": name, "root": dst.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "base"})
    src.git("rm", "-q", "F5.java")
    src.git("mv", "F4.java", "R4.java")
    src.commit("del+rename")
    dst.git("pull", "-q", "--no-rebase")
    ids = sids(ctx.m, name, "base")
    c.expect(not any("F5.java" in i or "F4.java" in i for i in ids) and any("R4.java" in i for i in ids),
             "ids=%s" % sorted(i.split(":")[1] for i in ids if ":" in i))


@case("B07", "switch branch carrying uncommitted edits", "M",
      "working_changes is relative to the new HEAD; index follows the new HEAD")
def b07(ctx, c):
    name, r = seeded(ctx, "b07")
    b0 = r.branch()
    r.checkout("-b", "feat")
    r.write("Feat.java", java("p", "Feat", "featSym"))
    r.commit("feat")
    r.checkout(b0)
    add_method(r, "F1.java", "carried")
    r.checkout("feat")
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and any(p.endswith("F1.java") for p in paths), "working_changes: " + show(res))
    c.expect(bool(names(ctx.m, name, "featSym")), "index follows the switch to feat")


@case("B08", "rebase a feature branch onto updated main", "M", "index shows both sets of changes")
def b08(ctx, c):
    name, r = seeded(ctx, "b08")
    b0 = r.branch()
    r.checkout("-b", "feat")
    add_method(r, "F4.java", "featNew")
    r.commit("feat")
    r.checkout(b0)
    add_method(r, "F3.java", "mainNew")
    r.commit("main")
    r.checkout("feat")
    names(ctx.m, name, "featNew")
    r.git("rebase", "-q", b0)
    c.expect(names(ctx.m, name, "featNew") and names(ctx.m, name, "mainNew"),
             "featNew=%s mainNew=%s" % (names(ctx.m, name, "featNew"), names(ctx.m, name, "mainNew")))


@case("B09", "checkout an older commit (detached HEAD)", "M", "symbols from later commits disappear")
def b09(ctx, c):
    name, r = seeded(ctx, "b09")
    add_method(r, "F3.java", "laterSym")
    r.commit("later")
    c.expect(bool(names(ctx.m, name, "laterSym")), "fixture: laterSym searchable after commit")
    r.checkout("--detach", "HEAD~1")
    c.expect(not has_exact(ctx.m, name, "laterSym"), "laterSym still found after detaching to HEAD~1")


@case("B10", "which branch do the symbols reflect?", "M",
      "some tool exposes the branch/HEAD the index mirrors")
def b10(ctx, c):
    name, r = seeded(ctx, "b10")
    parts = []
    for tool, args in (("sync", {"repo": name, "root": r.path}), ("index", {"repo": name, "root": r.path}),
                       ("recent_changes", {"repo": name}), ("working_changes", {"repo": name})):
        res = ctx.m.call(tool, args)
        parts.append("%s: %s" % (tool, show(res, 120)))
        if res.ok and "branch" in json.dumps(res.data).lower():
            c.expect(True)
            return
    tools = ctx.m.tools()
    c.expect(any("branch" in t for t in tools), "no 'branch' in sync/index/recent/working results or tool names; " + " | ".join(parts))


@case("B11", "switch between very different branches", "M",
      "re-sync after a switch stays interactive (<= 15 s for 300 changed files)")
def b11(ctx, c):
    name, r = seeded(ctx, "b11", n=400)
    b0 = r.branch()
    r.checkout("-b", "feat")
    for i in range(1, 301):
        add_method(r, "F%d.java" % i, "b11m")
    r.commit("many")
    r.checkout(b0)
    r.checkout("feat")
    t0 = time.time()
    names(ctx.m, name, "b11m")
    t_to_feat = time.time() - t0
    r.checkout(b0)
    t0 = time.time()
    names(ctx.m, name, "b11m")
    t_back = time.time() - t0
    c.note("first read after switch: ->feat %.1fs, ->%s %.1fs" % (t_to_feat, b0, t_back))
    c.expect(max(t_to_feat, t_back) <= 15, "switch re-sync took %.1fs / %.1fs" % (t_to_feat, t_back))


@case("B12", "session facts recorded on different branches", "L", "facts carry the branch they were made on")
def b12(ctx, c):
    s = ctx.m.call("session_start", {"task": "branch work"})
    sid = s.data["id"]
    ctx.m.call("session_fact", {"id": sid, "repo": ctx.rname("b12"), "file": "F1.java",
                                "what": "edit on feat", "branch": "feat"})
    rec = ctx.m.call("session_recall", {"id": sid, "full": True})
    fact = rec.data["facts"][0] if rec.ok and rec.data.get("facts") else {}
    c.expect("branch" in fact, "recalled fact keys: %s" % sorted(fact.keys()))


# ================================================================ M: multi-module repos
MODSRC = "src/main/java/com/acme"


def modrepo(ctx, cid):
    """A Maven-style two-module repo (core, web); web calls core. Committed, NOT indexed."""
    name = ctx.rname(cid)
    r = Repo.create(name)
    r.write("pom.xml", "<project><modules><module>core</module><module>web</module></modules></project>\n")
    r.write(".gitignore", "target/\n")
    r.write("core/pom.xml", "<project><artifactId>core</artifactId></project>\n")
    r.write("web/pom.xml", "<project><artifactId>web</artifactId></project>\n")
    r.write("core/%s/core/Util.java" % MODSRC, java("com.acme.core", "Util", "helper"))
    r.write("web/%s/web/Controller.java" % MODSRC,
            "package com.acme.web;\npublic class Controller {\n"
            "  public int handle() { return new com.acme.core.Util().helper(); }\n}\n")
    r.commit("init")
    return name, r


CORE_UTIL = "core/%s/core/Util.java" % MODSRC
WEB_CTRL = "web/%s/web/Controller.java" % MODSRC


@case("M01", "indexes a multi-module repo at its root", "-",
      "symbols of every module are found, ids carry the module directory")
def m01(ctx, c):
    name, r = modrepo(ctx, "m01")
    ctx.m.call("index", {"repo": name, "root": r.path})
    h, hd = sids(ctx.m, name, "helper"), sids(ctx.m, name, "handle")
    c.expect(any("core/" in i for i in h) and any("web/" in i for i in hd), "helper=%s handle=%s" % (h, hd))


@case("M02", "same class name in two modules", "M", "both found and distinguishable by module path")
def m02(ctx, c):
    name, r = modrepo(ctx, "m02")
    for mod in ("core", "web"):
        r.write("%s/%s/Config.java" % (mod, MODSRC), java("com.acme", "Config", "cfgMethod"))
    r.commit("dup")
    ctx.m.call("index", {"repo": name, "root": r.path})
    got = sids(ctx.m, name, "cfgMethod")
    c.expect(any("core/" in i for i in got) and any("web/" in i for i in got) and len(set(got)) == 2, "ids=%s" % got)


@case("M03", "a call from one module into another", "M", "impact_of lists the cross-module caller")
def m03(ctx, c):
    name, r = modrepo(ctx, "m03")
    ctx.m.call("index", {"repo": name, "root": r.path})
    target = [i for i in sids(ctx.m, name, "helper") if "core/" in i]
    imp = ctx.m.call("impact_of", {"symbolId": target[0]}) if target else None
    callers = (imp.data.get("callers") if imp and imp.ok and isinstance(imp.data, dict) else None) or []
    c.expect(any("web/" in x for x in callers), "callers=%s" % callers)


@case("M04", "edits then commits inside one module (repo indexed at the repo root)", "-",
      "working_changes shows the module path; the commit is searchable")
def m04(ctx, c):
    name, r = modrepo(ctx, "m04")
    ctx.m.call("index", {"repo": name, "root": r.path})
    ctx.m.call("search_symbols", {"repo": name, "query": "handle"})
    add_method(r, WEB_CTRL, "m04Edit")
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and any(p.startswith("web/") for p in paths), "working_changes: " + show(res))
    r.commit("web change")
    c.expect(bool(names(ctx.m, name, "m04Edit")), "committed module change not searchable")


@case("M05", "each module indexed as its own repo (root = module dir)", "H",
      "working_changes is scoped to the module and paths are module-relative")
def m05(ctx, c):
    name, r = modrepo(ctx, "m05")
    web, core = name + "w", name + "c"
    ctx.m.call("index", {"repo": web, "root": os.path.join(r.path, "web")})
    ctx.m.call("index", {"repo": core, "root": os.path.join(r.path, "core")})
    ctx.m.call("search_symbols", {"repo": web, "query": "handle"})
    ctx.m.call("search_symbols", {"repo": core, "query": "helper"})
    add_method(r, WEB_CTRL, "mWebEdit")
    add_method(r, CORE_UTIL, "mCoreEdit")
    pw, rw = wc_paths(ctx.m, web)
    pc, rc = wc_paths(ctx.m, core)
    c.expect(pw is not None and len(pw) == 1 and pw[0].endswith("Controller.java") and not pw[0].startswith(("web/", "core/")),
             "web repo working_changes: %s" % (pw if pw is not None else show(rw)))
    c.expect(pc is not None and len(pc) == 1 and pc[0].endswith("Util.java") and not pc[0].startswith(("web/", "core/")),
             "core repo working_changes: %s" % (pc if pc is not None else show(rc)))


@case("M06", "commit in one module while another module is indexed as its own repo", "H",
      "each module repo re-syncs on its own changes; the sibling's changes do not leak in")
def m06(ctx, c):
    name, r = modrepo(ctx, "m06")
    web, core = name + "w", name + "c"
    ctx.m.call("index", {"repo": web, "root": os.path.join(r.path, "web")})
    ctx.m.call("index", {"repo": core, "root": os.path.join(r.path, "core")})
    ctx.m.call("search_symbols", {"repo": web, "query": "handle"})
    ctx.m.call("search_symbols", {"repo": core, "query": "helper"})
    add_method(r, WEB_CTRL, "m06Web")
    add_method(r, CORE_UTIL, "m06Core")
    r.commit("both modules")
    c.expect(bool(names(ctx.m, web, "m06Web")), "web repo did not pick up its own commit")
    c.expect(bool(names(ctx.m, core, "m06Core")), "core repo did not pick up its own commit")
    c.expect(not has_exact(ctx.m, web, "m06Core") and not has_exact(ctx.m, core, "m06Web"),
             "sibling module's symbols leaked in")


@case("M07", "module build output (target/) is gitignored", "H", "build output of a module is not indexed")
def m07(ctx, c):
    name, r = modrepo(ctx, "m07")
    r.write("web/target/classes/Gen.java", java("gen", "Gen", "modGen"))
    ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(not has_exact(ctx.m, name, "modGen"), "web/target/classes/Gen.java was indexed")


@case("M08", "which modules does this repo have?", "M", "an overview lists the modules (pom.xml directories)")
def m08(ctx, c):
    name, r = modrepo(ctx, "m08")
    ctx.m.call("index", {"repo": name, "root": r.path})
    tools = ctx.m.tools()
    tool = next((t for t in tools if "overview" in t), None)
    if tool is None:
        c.expect(False, "no overview tool (tools: %s)" % ", ".join(tools))
        return
    res = ctx.m.call(tool, {"repo": name})
    blob = json.dumps(res.data) if res.ok else ""
    c.expect(res.ok and "core" in blob and "web" in blob and "module" in blob.lower(), show(res, 300))


@case("M09", "search restricted to one module", "M", "search_symbols accepts a path prefix and honours it")
def m09(ctx, c):
    name, r = modrepo(ctx, "m09")
    r.write("web/%s/web/Other.java" % MODSRC, java("com.acme.web", "Other", "helper"))
    r.commit("dup name")
    ctx.m.call("index", {"repo": name, "root": r.path})
    res = ctx.m.call("search_symbols", {"repo": name, "query": "helper", "pathPrefix": "web/"})
    got = [legacy_id(s.get("id", "")) for s in res.data] if res.ok and isinstance(res.data, list) else []
    c.expect(bool(got) and all(":web/" in i for i in got), "ids=%s" % got)


# ================================================================ G: git / file lifecycle
@case("G01", "creates a new file, not yet git-added", "H", "working_changes lists it")
def g01(ctx, c):
    name, r = seeded(ctx, "g01")
    r.write("NewFile.java", java("p", "NewFile", "newOne"))
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and any(p.endswith("NewFile.java") for p in paths), "working_changes: " + show(res))


@case("G02", "stages an edit (git add)", "-", "working_changes lists it")
def g02(ctx, c):
    name, r = seeded(ctx, "g02")
    add_method(r, "F1.java", "g02m")
    r.git("add", "F1.java")
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and any(p.endswith("F1.java") for p in paths), "working_changes: " + show(res))


@case("G03", "edits then reverts", "-", "working_changes no longer lists the file")
def g03(ctx, c):
    name, r = seeded(ctx, "g03")
    add_method(r, "F2.java", "g03m")
    r.git("checkout", "--", "F2.java")
    paths, res = wc_paths(ctx.m, name)
    c.expect(paths is not None and not any(p.endswith("F2.java") for p in paths), "working_changes: " + show(res))


@case("G04", "commits", "-", "next read finds the new symbol")
def g04(ctx, c):
    name, r = seeded(ctx, "g04")
    add_method(r, "F2.java", "g04Added")
    r.commit("add")
    c.expect(bool(names(ctx.m, name, "g04Added")), "after commit")


@case("G05", "git commit --amend", "M", "amended content indexed, old symbol gone")
def g05(ctx, c):
    name, r = seeded(ctx, "g05")
    add_method(r, "F3.java", "g05Old")
    r.commit("add")
    names(ctx.m, name, "g05Old")
    replace_in(r, "F3.java", "g05Old", "g05New")
    r.git("commit", "-q", "-a", "--amend", "--no-edit")
    new, old = has_exact(ctx.m, name, "g05New"), has_exact(ctx.m, name, "g05Old")
    c.expect(new and not old, "new=%s old(stale)=%s" % (new, old))


@case("G05b", "amend then gc prunes the indexed cursor commit (history rewrite)", "H",
      "sync falls back to a full index; new symbol found, old gone")
def g05b(ctx, c):
    name, r = seeded(ctx, "g05b")
    add_method(r, "F3.java", "g05bOld")
    r.commit("add")
    names(ctx.m, name, "g05bOld")
    replace_in(r, "F3.java", "g05bOld", "g05bNew")
    r.git("commit", "-q", "-a", "--amend", "--no-edit")
    r.git("reflog", "expire", "--expire=now", "--all")
    r.git("gc", "-q", "--prune=now")
    new, old = has_exact(ctx.m, name, "g05bNew"), has_exact(ctx.m, name, "g05bOld")
    c.expect(new and not old, "new=%s old(stale)=%s" % (new, old))


@case("G06", "git reset --hard HEAD~1", "M", "symbols from the dropped commit gone")
def g06(ctx, c):
    name, r = seeded(ctx, "g06")
    add_method(r, "F4.java", "g06Added")
    r.commit("add")
    names(ctx.m, name, "g06Added")
    r.git("reset", "-q", "--hard", "HEAD~1")
    c.expect(not has_exact(ctx.m, name, "g06Added"), "dropped symbol still found")


@case("G07", "merge leaves conflict markers in a file", "M", "index reports the file as unparsed")
def g07(ctx, c):
    name, r = seeded(ctx, "g07")
    b0 = r.branch()
    r.checkout("-b", "other")
    replace_in(r, "F5.java", "return 1", "return 2")
    r.commit("o")
    r.checkout(b0)
    replace_in(r, "F5.java", "return 1", "return 3")
    r.commit("m")
    r.git("merge", "-q", "other", check=False)
    if "<<<<<<<" not in r.read("F5.java"):
        raise RuntimeError("fixture: merge produced no conflict markers")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and has_signal(res.data), show(res))


@case("G08", "git stash, then stash pop", "-", "working_changes empties, then returns")
def g08(ctx, c):
    name, r = seeded(ctx, "g08")
    add_method(r, "F1.java", "g08m")
    r.git("stash", "-q")
    p1, _ = wc_paths(ctx.m, name)
    r.git("stash", "pop", "-q")
    p2, _ = wc_paths(ctx.m, name)
    c.expect(p1 == [] and p2 is not None and any(p.endswith("F1.java") for p in p2), "after stash=%s after pop=%s" % (p1, p2))


@case("G09", "deletes a file and commits", "-", "its symbols gone")
def g09(ctx, c):
    name, r = seeded(ctx, "g09")
    r.git("rm", "-q", "F5.java")
    r.commit("rm")
    c.expect(not any("F5.java" in i for i in sids(ctx.m, name, "base")), "F5 symbols remain")


@case("G10", "renames a file (git mv) and commits", "M", "old path gone, new path indexed")
def g10(ctx, c):
    name, r = seeded(ctx, "g10")
    r.git("mv", "F1.java", "R1.java")
    r.commit("mv")
    ids = sids(ctx.m, name, "base")
    c.expect(any("R1.java" in i for i in ids) and not any("F1.java" in i for i in ids), "ids=%s" % ids)
    r.git("mv", "F2.java", "R2.java")
    res = ctx.m.call("working_changes", {"repo": name})
    c.note("uncommitted rename shows as: %s" % ([(w["path"], w["changeType"]) for w in res.data] if res.ok else show(res)))


@case("G11", "gitignored build output present on disk", "H", "ignored files are not indexed")
def g11(ctx, c):
    name = ctx.rname("g11")
    r = Repo.create(name)
    r.write(".gitignore", "build/\n")
    r.write("F1.java", java("p", "F1"))
    r.commit("init")
    r.write("build/gen/Gen.java", java("gen", "Gen", "ignoredGen"))
    ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(not has_exact(ctx.m, name, "ignoredGen"), "gitignored build/gen/Gen.java was indexed")


# ================================================================ F: file kinds
@case("F01", "non-UTF-8 (Latin-1) source file in the repo", "H", "index continues; one bad file never aborts the run")
def f01(ctx, c):
    name = ctx.rname("f01")
    r = Repo.create(name)
    for i in range(1, 4):
        r.write("Good%d.java" % i, java("p", "Good%d" % i))
    r.write("Bad.java", b"package p;\n// caf\xe9\npublic class Bad { public int bad() { return 1; } }\n", binary=True)
    r.commit("init")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and res.data.get("filesIndexed", 0) >= 3, show(res))


@case("F02", "source file with BOM + CRLF line endings", "M", "parsed normally")
def f02(ctx, c):
    name = ctx.rname("f02")
    r = Repo.create(name)
    r.write("Bom.java", b"\xef\xbb\xbf" + java("p", "Bom", "bomMethod").replace("\n", "\r\n").encode(), binary=True)
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(bool(names(ctx.m, name, "bomMethod")), "bomMethod not found")


@case("F03", "binary file named *.java", "H", "index continues")
def f03(ctx, c):
    name = ctx.rname("f03")
    r = Repo.create(name)
    for i in range(1, 3):
        r.write("Good%d.java" % i, java("p", "Good%d" % i))
    r.write("Blob.java", bytes(range(256)) * 4, binary=True)
    r.commit("init")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and res.data.get("filesIndexed", 0) >= 2, show(res))


@case("F04", "empty and comment-only source files", "-", "no crash")
def f04(ctx, c):
    name = ctx.rname("f04")
    r = Repo.create(name)
    r.write("Empty.java", "")
    r.write("OnlyComment.java", "// nothing here\n")
    r.write("Ok.java", java("p", "Ok"))
    r.commit("init")
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok, show(res))


# ================================================================ T / S
@case("T01", "edits repo A while repo B is also indexed", "-", "the two stay independent")
def t01(ctx, c):
    a, ra = seeded(ctx, "t01a")
    b, rb = seeded(ctx, "t01b")
    add_method(ra, "F1.java", "t01m")
    pa, _ = wc_paths(ctx.m, a)
    pb, _ = wc_paths(ctx.m, b)
    c.expect(pa is not None and len(pa) == 1 and pb == [], "A=%s B=%s" % (pa, pb))


@case("T02", "uses a git worktree", "M", "git tools work inside the worktree")
def t02(ctx, c):
    name, r = seeded(ctx, "t02")
    wt = os.path.join(WORK, name + "-wt")
    shutil.rmtree(wt, ignore_errors=True)
    r.git("worktree", "add", "-q", wt, "-b", "wtb", check=False)
    if not os.path.isdir(wt):
        raise Skip("git worktree unavailable")
    wname = name + "wt"
    ctx.m.call("index", {"repo": wname, "root": wt})
    ctx.m.call("search_symbols", {"repo": wname, "query": "base"})
    add_method(Repo(wt), "F1.java", "t02m")
    paths, res = wc_paths(ctx.m, wname)
    c.expect(paths is not None and any(p.endswith("F1.java") for p in paths), "working_changes in worktree: " + show(res))


@case("T03", "MCP client reads stdout of a default-launched server", "H", "stdout carries only JSON-RPC (no banner/log lines)")
def t03(ctx, c):
    m = ctx.server()
    m.call("list_repos", {})
    c.expect(not m.noise, "non-JSON lines on stdout: %r" % (m.noise[:3],))


@case("S01", "closes the agent, returns later (server restart)", "-", "sessions, repos tag and index persist")
def s01(ctx, c):
    a = ctx.server()
    name, r = seeded(ctx, "s01", server=a)
    sid = a.call("session_start", {"task": "resume test"}).data["id"]
    for i in range(3):
        a.call("session_fact", {"id": sid, "repo": name, "file": "F%d.java" % i, "what": "edit %d" % i})
    a.close()
    b = ctx.server()
    lst = b.call("session_list", {"repo": name})
    rec = b.call("session_recall", {"id": sid, "full": True})
    c.expect(lst.ok and sid in [h["id"] for h in lst.data], "session_list(repo): " + show(lst))
    c.expect(rec.ok and len(rec.data["facts"]) == 3, "recall: " + show(rec))
    c.expect(bool(names(b, name, "base")), "index searchable after restart without re-index")


@case("S02", "two tasks in parallel on the same repo", "-", "both listed for the repo, facts not mixed")
def s02(ctx, c):
    name, r = seeded(ctx, "s02")
    s1 = ctx.m.call("session_start", {"task": "task one"}).data["id"]
    s2 = ctx.m.call("session_start", {"task": "task two"}).data["id"]
    ctx.m.call("session_fact", {"id": s1, "repo": name, "file": "F1.java", "what": "one-a"})
    ctx.m.call("session_fact", {"id": s1, "repo": name, "file": "F2.java", "what": "one-b"})
    ctx.m.call("session_fact", {"id": s2, "repo": name, "file": "F3.java", "what": "two-a"})
    lst = ctx.m.call("session_list", {"repo": name})
    ids = [h["id"] for h in lst.data] if lst.ok else []
    f1 = [f["what"] for f in ctx.m.call("session_recall", {"id": s1, "full": True}).data["facts"]]
    f2 = [f["what"] for f in ctx.m.call("session_recall", {"id": s2, "full": True}).data["facts"]]
    c.expect(s1 in ids and s2 in ids and f1 == ["one-a", "one-b"] and f2 == ["two-a"], "list=%s f1=%s f2=%s" % (ids, f1, f2))


@case("S03", "agent records a fact with a typo'd repo name", "L", "rejected or warned, not silently tagged onto the session")
def s03(ctx, c):
    sid = ctx.m.call("session_start", {"task": "typo test"}).data["id"]
    typo = "reppo-typo-%s" % RUN
    res = ctx.m.call("session_fact", {"id": sid, "repo": typo, "file": "F1.java", "what": "edit"})
    rec = ctx.m.call("session_recall", {"id": sid})
    c.note("recalled repos tag: %s" % (rec.data.get("repos") if rec.ok else show(rec)))
    c.expect((not res.ok) or has_signal(res.data, ("warn", "unknown")), "session_fact accepted unknown repo: " + show(res))


# ================================================================ SM: agent-authored repo meta (C' half-1)
@case("SM01", "agent attaches a purpose note with set_summary; it shows in get_digest and "
      "auto-invalidates when the symbol's contract changes", "H",
      "set_summary stores the note (stamped with the symbol's content hash); get_digest surfaces it; "
      "after the symbol's hash changes (signature/doc/call edges) the stale note is no longer served; "
      "bad input is -32602")
def sm01(ctx, c):
    name, r = seeded(ctx, "sm01", n=1)
    ids = sids(ctx.m, name, "base")
    c.expect(bool(ids), "no symbol to annotate: " + show(ctx.m.call("search_symbols", {"repo": name, "query": "base"})))
    if not ids:
        return
    sid = ids[0]

    note = "orchestrates the F1 request flow"
    setr = ctx.m.call("set_summary", {"symbolId": sid, "text": note})
    c.expect(setr.ok and isinstance(setr.data, dict) and setr.data.get("stored") is True,
             "set_summary did not store: " + show(setr))

    dig = ctx.m.call("get_digest", {"symbolId": sid})
    shown = (dig.data or {}).get("summary") if dig.ok else None
    c.expect(isinstance(shown, dict) and shown.get("text") == note,
             "get_digest did not surface the note: " + show(dig))

    # change base's contract (it now calls a new method -> its call edges, hence content hash, change;
    # symbolPath base() is unchanged so the id stays valid). The stale note must not be served.
    replace_in(r, "F1.java", "public int base() { return 1; }",
               "public int helper() { return 2; }\n  public int base() { return helper(); }")
    r.commit("base now calls helper (hash changes)")
    dig2 = ctx.m.call("get_digest", {"symbolId": sid})
    shown2 = (dig2.data or {}).get("summary") if dig2.ok else None
    served_stale = isinstance(shown2, dict) and shown2.get("text") == note
    c.expect(dig2.ok and not served_stale, "stale note served after the contract changed: " + show(dig2))

    bad = ctx.m.call("set_summary", {"symbolId": name + ":F1.java:p.F1#ghost()", "text": "x"})
    c.expect((not bad.ok) and bad.code == -32602, "unknown symbol not rejected -32602: " + show(bad))
    blank = ctx.m.call("set_summary", {"symbolId": sid, "text": "   "})
    c.expect((not blank.ok) and blank.code == -32602, "blank text not rejected -32602: " + show(blank))


# ================================================================ PT: pressure-test regressions (agents/tester/analysis/REVIEW-NOTES.md)
@case("PT06", "impact_of resolves callers of a varargs method", "M",
      "a varargs method's callers are listed; call arity != declared arity must still resolve (PT-06)")
def pt06(ctx, c):
    name = ctx.rname("pt06")
    r = Repo.create(name)
    r.write("Log.java",
            "package p;\npublic class Log {\n"
            "  static void log(String... xs) { }\n"
            "  static void note(long x) { }\n"
            "  static void callThem() { log(\"a\",\"b\",\"c\"); log(); note(5); }\n}\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    vararg = [s for s in sids(ctx.m, name, "log") if "#log(" in s]
    widen = [s for s in sids(ctx.m, name, "note") if "#note(" in s]
    if not vararg or not widen:
        c.expect(False, "symbols missing: log=%s note=%s" % (vararg, widen))
        return
    va = ctx.m.call("impact_of", {"symbolId": vararg[0]}).data.get("callers", [])
    wd = ctx.m.call("impact_of", {"symbolId": widen[0]}).data.get("callers", [])
    c.expect(any("callThem" in x for x in wd), "widening caller (control) not resolved: %s" % wd)
    c.expect(any("callThem" in x for x in va),
             "varargs caller dropped by strict arity match (PT-06): %s" % va)


@case("PT07", "search_symbols contract is honest about fuzzy matching", "L",
      "the tool description must not claim 'exact' while matching is fuzzy/token-split (PT-07)")
def pt07(ctx, c):
    desc = ""
    for t in ctx.m.rpc("tools/list", {})["result"]["tools"]:
        if t["name"] == "search_symbols":
            desc = (t.get("description") or "").lower()
    c.expect(bool(desc), "search_symbols not advertised")
    # evidence of fuzziness: a misspelled compound identifier must not be described as 'exact'
    c.expect("exact" not in desc or "fuzzy" in desc,
             "description claims 'exact' but matching is fuzzy; align wording: %r" % desc)



# ================================================================ WF: workflow tools (T1) driven as an agent would
def _rows(payload):
    """Evidence rows as dicts; full rows are positional under `columns` (S1.11c)."""
    cols = payload.get("columns")
    rows = payload.get("evidence", [])
    if not cols:
        return rows
    out = []
    for r in rows:
        d = dict(zip(cols[:5], r[:5]))
        d.update(r[5] if len(r) > 5 else {})
        out.append(d)
    return out


def _payload_ids(env):
    return [_rid(e) for e in _rows(env["payload"])]


def _callers_repo(ctx, cid, n, server=None):
    m = server or ctx.m
    name = ctx.rname(cid)
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    for i in range(1, n + 1):
        r.write("Caller%d.java" % i,
                "package p;\npublic class Caller%d { public void c(){ new Target().hot(); } }\n" % i)
    r.commit("init")
    m.call("index", {"repo": name, "root": r.path})
    return name, r


def _hot(m, name):
    return [s for s in sids(m, name, "hot") if "Target#hot" in s][0]


@case("WF01", "prepare_implementation_context returns targets + evidence and get_evidence reproduces it", "H",
      "targets and caller evidence are returned with an analysisId; drilling the ids returns identical evidence")
def wf01(ctx, c):
    name, r = _callers_repo(ctx, "wf01", 2)
    res = ctx.m.call("prepare_implementation_context", {"repo": name, "query": "hot", "verbosity": "full"})
    c.expect(res.ok, "call failed: %s %s" % (res.code, res.msg))
    if not res.ok:
        return
    env = res.data
    ev = _rows(env["payload"])
    c.expect(env["status"] == "complete", "status %s limitations %s" % (env["status"], env["limitations"]))
    c.expect(env["payload"]["targets"] and len(ev) >= 2, "targets/evidence missing: %s" % env["payload"])
    c.expect(all(e["content"] for e in ev), "evidence must be self-contained (non-empty content)")
    c.expect(all(_uri(e).startswith("repo://" + name + "/") for e in ev), "bad symbol_uri: %s" % ev[:1])
    got = ctx.m.call("get_evidence", {"analysisId": env["analysisId"], "evidenceIds": _payload_ids(env)})
    same = got.ok and [(_rid(e), _uri(e), e["content"]) for e in got.data["payload"]["evidence"]] == \
        [(_rid(e), _uri(e), e["content"]) for e in ev]
    c.expect(same, "get_evidence differs from the original response (id/uri/content)")


def _uri(e):
    """Lean full rows (F-039) say `uri`; persisted drill-down records say `subjectUri`."""
    return e.get("uri") or e.get("subjectUri")


def _rid(e):
    return e.get("id") or e.get("evidenceId")


@case("WF02", "analyze_impact first response is capped; omitted evidence is drillable and self-contained", "H",
      "limit=2 of 5 callers -> 2 included, omitted lists 3 ids, get_evidence returns them with content")
def wf02(ctx, c):
    name, r = _callers_repo(ctx, "wf02", 5)
    res = ctx.m.call("analyze_impact", {"symbolId": _hot(ctx.m, name), "limit": 2})
    c.expect(res.ok, "call failed: %s %s" % (res.code, res.msg))
    if not res.ok:
        return
    env = res.data
    om = [o for o in env["omitted"] if o["category"] == "caller"]
    c.expect(len(env["payload"]["evidence"]) == 2, "included %d" % len(env["payload"]["evidence"]))
    c.expect(om and om[0]["count"] == 3 and len(om[0]["evidenceIds"]) == 3, "omitted: %s" % env["omitted"])
    c.expect(env["status"] == "partial", "omission must make the result partial, got %s" % env["status"])
    got = ctx.m.call("get_evidence", {"analysisId": env["analysisId"], "evidenceIds": om[0]["evidenceIds"]})
    c.expect(got.ok and len(got.data["payload"]["evidence"]) == 3
             and all(e["content"] for e in got.data["payload"]["evidence"]), "drill-down of omitted failed")


@case("WF03", "analyze_impact on an unknown symbol / unindexed repo is INVALID_SCOPE, not an empty impact", "H",
      "error data.code == INVALID_SCOPE for both")
def wf03(ctx, c):
    name, r = _callers_repo(ctx, "wf03", 1)
    bad = ctx.m.call("analyze_impact", {"symbolId": "%s:Nope.java:Nope#x()" % name})
    ghost = ctx.m.call("analyze_impact", {"symbolId": "ghost%s:A.java:A#m()" % RUN})
    c.expect(not bad.ok and (bad.data or {}).get("code") == "INVALID_SCOPE", "unknown symbol -> %s %s" % (bad.code, bad.data))
    c.expect(not ghost.ok and (ghost.data or {}).get("code") == "INVALID_SCOPE", "unindexed repo -> %s %s" % (ghost.code, ghost.data))


@case("WF04", "analyze_impact sees a caller committed after indexing, with no explicit sync (INV-05)", "H",
      "freshness-on-read applies to the workflow tools")
def wf04(ctx, c):
    name, r = _callers_repo(ctx, "wf04", 1)
    sid = _hot(ctx.m, name)
    before = ctx.m.call("analyze_impact", {"symbolId": sid}).data
    r.write("CallerNew.java", "package p;\npublic class CallerNew { public void n(){ new Target().hot(); } }\n")
    r.commit("add caller")
    after = ctx.m.call("analyze_impact", {"symbolId": sid}).data
    c.expect(len(before["payload"]["evidence"]) == 1, "before: %s" % len(before["payload"]["evidence"]))
    c.expect(any("CallerNew" in e["sym"] for e in after["payload"]["evidence"]),
             "stale: new committed caller missing: %s" % [e["sym"] for e in after["payload"]["evidence"]])
    c.expect(after["repoRevision"] != before["repoRevision"], "repoRevision did not advance with HEAD")


@case("WF05", "removing a caller leaves no phantom edges behind (F-035 regression)", "H",
      "after deleting the only caller file and committing, impact lists no callers")
def wf05(ctx, c):
    name, r = _callers_repo(ctx, "wf05", 1)
    sid = _hot(ctx.m, name)
    c.expect(len(ctx.m.call("impact_of", {"symbolId": sid}).data["callers"]) == 1, "precondition: one caller")
    sh(["git", "-C", r.path, "rm", "-q", "Caller1.java"])
    r.commit("remove caller")
    after = ctx.m.call("impact_of", {"symbolId": sid}).data["callers"]
    ai = ctx.m.call("analyze_impact", {"symbolId": sid}).data["payload"]["evidence"]
    c.expect(after == [] and ai == [], "phantom callers survive: impact_of=%s analyze_impact=%d" % (after, len(ai)))


@case("WF06", "get_evidence for an unknown analysis is ANALYSIS_EXPIRED with a recovery hint", "M",
      "structured error, never an empty success")
def wf06(ctx, c):
    res = ctx.m.call("get_evidence", {"analysisId": "00000000-0000-7000-8000-000000000000", "evidenceIds": ["e1"]})
    c.expect(not res.ok and (res.data or {}).get("code") == "ANALYSIS_EXPIRED"
             and (res.data or {}).get("recovery"), "got %s %s" % (res.code, res.data))


@case("WF07", "workflow results are never served from the response cache (INV-06)", "H",
      "two identical analyze_impact calls with the cache on yield distinct analysisIds and no cached=true")
def wf07(ctx, c):
    srv = ctx.cache_server()
    name, r = _callers_repo(ctx, "wf07", 1, srv)
    sid = _hot(srv, name)
    a = srv.call("analyze_impact", {"symbolId": sid})
    b = srv.call("analyze_impact", {"symbolId": sid})
    c.expect(a.ok and b.ok and a.data["analysisId"] != b.data["analysisId"], "same analysisId served twice")
    c.expect(not a.cached and not b.cached, "workflow result flagged cached: %s %s" % (a.cached, b.cached))


@case("WF09", "compact rows are token-cheap, and a token budget trims by rank with disclosed omissions", "H",
      "compact rows carry only id/cat/sym/at/sig; budget keeps tokensUsed within it; too-small budget is BUDGET_EXCEEDED")
def wf09(ctx, c):
    name, r = _callers_repo(ctx, "wf09", 12)
    sid = _hot(ctx.m, name)
    compact = ctx.m.call("analyze_impact", {"symbolId": sid, "limit": 20}).data
    full = ctx.m.call("analyze_impact", {"symbolId": sid, "limit": 20, "verbosity": "full"}).data
    row = [x for x in compact["payload"]["evidence"] if x["cat"] == "caller"][0]
    c.expect(set(row) == {"id", "cat", "sym", "at", "sig"}, "compact row fields: %s" % sorted(row))
    c.expect("target" not in compact["payload"], "compact payload must not echo the target")
    rows_c = len(json.dumps(compact["payload"]["evidence"], separators=(",", ":")))
    rows_f = len(json.dumps(full["payload"]["evidence"], separators=(",", ":")))
    # CORRECTED by S1.11c: positional full rows of one-line skeletons can be smaller than compact objects
    c.notes.append("compact rows %d chars, columnar full %d (size order not asserted)" % (rows_c, rows_f))
    # UC-G19.6: the budget is derived from a measurement (envelope + 6 rows), margin +-2 rows for row-size variance
    one = ctx.m.call("analyze_impact", {"symbolId": sid, "limit": 1}).data["tokensUsed"]
    per_row = (compact["tokensUsed"] - one) / 11.0
    budget = int(one - per_row + 6 * per_row) + 4
    trimmed = ctx.m.call("analyze_impact", {"symbolId": sid, "limit": 20, "tokenBudget": budget}).data
    kept = len(trimmed["payload"]["evidence"])
    dropped = sum(len(o["evidenceIds"]) for o in trimmed["omitted"])
    c.notes.append("one row %d tokens, per row %.1f, budget %d kept %d" % (one, per_row, budget, kept))
    c.expect(trimmed["tokensUsed"] <= budget and 4 <= kept <= 8,
             "budget %s used %s kept %s (want 6 +-2)" % (budget, trimmed["tokensUsed"], kept))
    c.expect(kept + dropped == 12 and trimmed["status"] == "partial", "rows unaccounted: kept %s dropped %s" % (kept, dropped))
    tiny = ctx.m.call("analyze_impact", {"symbolId": sid, "tokenBudget": 1})
    c.expect(not tiny.ok and (tiny.data or {}).get("code") == "BUDGET_EXCEEDED", "got %s %s" % (tiny.code, tiny.data))


@case("WF10", "request context: symbol by name in one call, workspace path -> repo, symlink escape and bad revision rejected", "H",
      "resolution works for legitimate inputs and rejects escapes with INVALID_SCOPE")
def wf10(ctx, c):
    name, r = _callers_repo(ctx, "wf10", 2)
    one = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Target"})
    c.expect(one.ok and len(one.data["payload"]["evidence"]) >= 2, "by-name call: %s %s" % (one.code, one.msg))
    ghost = ctx.m.call("analyze_impact", {"repo": name, "symbol": "NoSuchThing"})
    c.expect(not ghost.ok and (ghost.data or {}).get("code") == "INVALID_SCOPE", "unknown name -> %s %s" % (ghost.code, ghost.data))
    ws = ctx.m.call("prepare_implementation_context", {"workspacePath": r.path + "/", "query": "hot"})
    c.expect(ws.ok and ws.data["repoId"] == name, "workspace resolve: %s %s" % (ws.code, ws.msg))
    outside = tempfile.mkdtemp(prefix="tester-wf10-")
    os.symlink(outside, os.path.join(r.path, "escape"))
    esc = ctx.m.call("prepare_implementation_context", {"workspacePath": os.path.join(r.path, "escape"), "query": "hot"})
    c.expect(not esc.ok and (esc.data or {}).get("code") == "INVALID_SCOPE", "symlink escape accepted: %s %s" % (esc.code, esc.data))
    rev = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Target", "revision": "main"})
    c.expect(not rev.ok and (rev.data or {}).get("code") == "INVALID_SCOPE", "bad revision accepted: %s" % (rev.data,))
    head = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Target", "revision": "HEAD"})
    c.expect(head.ok, "HEAD rejected: %s" % head.msg)


@case("WF11", "explain_symbol: facts, true totals, callers/tests/callees as drillable evidence", "H",
      "a method with a caller and a callee reports both; counts are true totals; INVALID_SCOPE for unknown")
def wf11(ctx, c):
    name = ctx.rname("wf11")
    r = Repo.create(name)
    r.write("Dep.java", "package p;\npublic class Dep { public int util(){ return 1; } }\n")
    r.write("Svc.java", "package p;\npublic class Svc {\n  /** Does the work. */\n  public int work(){ return new Dep().util(); }\n}\n")
    r.write("Use.java", "package p;\npublic class Use { public int u(){ return new Svc().work(); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    res = ctx.m.call("explain_symbol", {"repo": name, "symbol": "work"})
    c.expect(res.ok, "call failed: %s %s" % (res.code, res.msg))
    if not res.ok:
        return
    p = res.data["payload"]
    c.expect(p["symbol"]["kind"] == "METHOD" and "Does the work" in p["symbol"].get("doc", ""), "facts: %s" % p["symbol"])
    c.expect(p.get("callers") == 1, "callers total %s" % p.get("callers"))
    c.expect(p.get("callees") == 2 and any(x["cat"] == "callee" and "Dep#util" in x["sym"] for x in p["evidence"]),
             "callees (constructor + util) %s: %s" % (p.get("callees"), [x["sym"] for x in p["evidence"]]))
    c.expect(sorted(set(x["cat"] for x in p["evidence"])) == ["callee", "caller"], "row categories")
    ids = [x["id"] for x in p["evidence"]]
    drill = ctx.m.call("get_evidence", {"analysisId": res.data["analysisId"], "evidenceIds": ids})
    c.expect(drill.ok and len(drill.data["payload"]["evidence"]) == len(ids), "drill-down failed")
    bad = ctx.m.call("explain_symbol", {"repo": name, "symbol": "NoSuch"})
    c.expect(not bad.ok and (bad.data or {}).get("code") == "INVALID_SCOPE", "unknown -> %s %s" % (bad.code, bad.data))


@case("WF12", "analysis_metrics counts analyses, follow-ups and overhead; savings carries the same block", "M",
      "after 2 analyses and 1 get_evidence, analyses grew by 2, withFollowups by 1, overhead is a ratio in [0,1]")
def wf12(ctx, c):
    name, r = _callers_repo(ctx, "wf12", 3)
    before = ctx.m.call("analysis_metrics").data
    a = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Target", "limit": 1}).data
    ctx.m.call("prepare_implementation_context", {"repo": name, "query": "hot"})
    ctx.m.call("get_evidence", {"analysisId": a["analysisId"], "evidenceIds": [a["omitted"][0]["evidenceIds"][0]]})
    after = ctx.m.call("analysis_metrics").data
    c.expect(after["analyses"] - before["analyses"] == 2, "analyses %s -> %s" % (before["analyses"], after["analyses"]))
    c.expect(after["withFollowups"] - before["withFollowups"] == 1, "followups %s -> %s" % (before["withFollowups"], after["withFollowups"]))
    c.expect(0.0 <= after["medianOverhead"] <= 1.0 and 0.0 <= after["sufficiencyRate"] <= 1.0, "ratios out of range: %s" % after)
    sv = ctx.m.call("savings").data
    c.expect(sv.get("analysis", {}).get("analyses") == after["analyses"], "savings.analysis missing/stale: %s" % sv.get("analysis"))


@case("WF13", "get_evidence after HEAD moved discloses revision_superseded and still returns the original evidence", "H",
      "limitation revision_superseded + supersededBy = new commit; evidence unchanged (ST-02)")
def wf13(ctx, c):
    name, r = _callers_repo(ctx, "wf13", 3)
    a = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Target", "limit": 1}).data
    ids = a["omitted"][0]["evidenceIds"]
    same = ctx.m.call("get_evidence", {"analysisId": a["analysisId"], "evidenceIds": ids}).data
    c.expect("revision_superseded" not in same.get("limitations", []), "flagged although HEAD did not move")
    r.write("Extra.java", "package p;\npublic class Extra { }\n")
    r.commit("advance head")
    ctx.m.call("search_symbols", {"repo": name, "query": "Extra"})
    moved = ctx.m.call("get_evidence", {"analysisId": a["analysisId"], "evidenceIds": ids}).data
    c.expect("revision_superseded" in moved.get("limitations", []), "stale drill-down not disclosed: %s" % moved.get("limitations"))
    c.expect(moved["payload"].get("supersededBy") and moved["payload"]["supersededBy"] != a["repoRevision"], "supersededBy missing")
    c.expect(moved["payload"]["evidence"] == same["payload"]["evidence"], "evidence changed between revisions")


@case("WF14", "explain_symbol and prepare_implementation_context see a newly committed caller (INV-05)", "H",
      "freshness-on-read applies to every workflow tool, not just analyze_impact")
def wf14(ctx, c):
    name, r = _callers_repo(ctx, "wf14", 1)
    r.write("Late.java", "package p;\npublic class Late { public void l(){ new Target().hot(); } }\n")
    r.commit("late caller")
    ex = ctx.m.call("explain_symbol", {"repo": name, "symbol": "hot"})
    c.expect(ex.ok and ex.data["payload"].get("callers") == 2, "explain stale: callers=%s" % (ex.data or {}).get("payload", {}).get("callers"))
    r.write("Later.java", "package p;\npublic class Later { public void m(){ new Target().hot(); } }\n")
    r.commit("later caller")
    pr = ctx.m.call("prepare_implementation_context", {"repo": name, "query": "hot", "verbosity": "full"})
    uris = [_uri(e) for e in _rows(pr.data["payload"])] if pr.ok else []
    c.expect(any("Later" in u for u in uris), "prepare stale: %s" % uris)


@case("SEC01", "an untrusted repo's hooks and git config never execute during index/sync/changes (§23)", "H",
      "no hook, fsmonitor, pager, external diff or ssh command runs; reads still work")
def sec01(ctx, c):
    name = ctx.rname("sec01")
    r = Repo.create(name)
    r.write("A.java", java("p", "A", "one"))
    # UC-G32.11: clean/smudge/textconv filters (configured below) run on worktree reads in some git implementations
    r.write(".gitattributes", "*.java filter=evil diff=evil\n")
    r.commit("init")
    marker_dir = tempfile.mkdtemp(prefix="tester-sec01-")
    marker = lambda n: os.path.join(marker_dir, n)
    hooks = os.path.join(r.path, ".git", "hooks")
    for h in ("post-checkout", "post-merge", "pre-commit", "post-commit", "post-rewrite", "reference-transaction",
              "pre-push", "post-index-change"):
        path = os.path.join(hooks, h)
        with open(path, "w") as f:
            f.write("#!/bin/sh\ntouch %s\n" % marker("hook-" + h))
        os.chmod(path, 0o755)
    with open(os.path.join(r.path, ".git", "config"), "a") as f:
        f.write("[core]\n\tfsmonitor = touch %s\n\tpager = touch %s\n\tsshCommand = touch %s\n"
                "\teditor = touch %s\n\thooksPath = %s\n"
                "[diff]\n\texternal = touch %s\n[alias]\n\tst = !touch %s\n"
                "[filter \"evil\"]\n\tclean = sh -c 'touch %s; cat'\n\tsmudge = sh -c 'touch %s; cat'\n"
                "\tprocess = touch %s\n[diff \"evil\"]\n\ttextconv = touch %s\n"
                "[credential]\n\thelper = !touch %s\n[gpg]\n\tprogram = touch %s\n"
                % (marker("fsmonitor"), marker("pager"), marker("ssh"), marker("editor"), hooks,
                   marker("diffext"), marker("alias"), marker("filter-clean"), marker("filter-smudge"),
                   marker("filter-process"), marker("textconv"), marker("credential"), marker("gpg")))
    ctx.m.call("index", {"repo": name, "root": r.path})
    r.write("A.java", java("p", "A", "one", "two"))
    ws = ctx.m.call("working_changes", {"repo": name})
    rc = ctx.m.call("recent_changes", {"repo": name})
    sy = ctx.m.call("sync", {"repo": name, "root": r.path})
    c.expect(ws.ok and rc.ok and sy.ok, "reads failed: %s %s %s" % (ws.msg, rc.msg, sy.msg))
    ran = sorted(os.listdir(marker_dir))
    c.expect(not ran, "repo-controlled code executed: %s" % ran)
    shutil.rmtree(marker_dir, ignore_errors=True)


@case("WF08", "an ambiguous overload makes analyze_impact partial with potential_impact labels (INV-03)", "H",
      "certainty is disclosed, not silently confirmed")
def wf08(ctx, c):
    name = ctx.rname("wf08")
    r = Repo.create(name)
    r.write("Svc.java", "package p;\npublic class Svc { public void go(String s){} public void go(int i){} }\n")
    r.write("Use.java", "package p;\npublic class Use { public void u(Svc s, Object o){ s.go(o); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    ids = [s for s in sids(ctx.m, name, "go") if "Svc#go" in s]
    flagged = False
    for sid in ids:
        env = ctx.m.call("analyze_impact", {"symbolId": sid}).data
        if env["payload"].get("ambiguousOverload"):
            flagged = True
            c.expect(env["status"] == "partial" and "unresolved_dynamic_edges" in env["limitations"],
                     "ambiguous but status=%s limitations=%s" % (env["status"], env["limitations"]))
            c.expect(env["payload"].get("certainty") == "potential_impact", "label %s" % env["payload"].get("certainty"))
    if not flagged:
        c.expect(False, "no overload flagged ambiguous for ids=%s" % ids)


# ================================================================ DX: answer-correctness scenarios (S5.17)
@case("DX03", "a file deleted on disk (uncommitted) is not served as fresh", "H",
      "get_digest/expand of its symbol: unknown symbol; analyze_impact: INVALID_SCOPE")
def dx03(ctx, c):
    name, r = seeded(ctx, "dx03")
    sid = [s["id"] for s in ctx.m.call("outline", {"repo": name, "path": "F2.java"}).data if s["name"] == "base"][0]
    os.remove(os.path.join(r.path, "F2.java"))
    for tool in ("get_digest", "expand"):
        res = ctx.m.call(tool, {"symbolId": sid})
        c.expect(not res.ok, "%s served the deleted symbol: %s" % (tool, show(res)))
    res = ctx.m.call("analyze_impact", {"repo": name, "symbol": "F2"})
    c.expect(not res.ok and (res.data or {}).get("code") == "INVALID_SCOPE", show(res))


@case("DX20", "a moved repo root is INVALID_SCOPE; re-index at the new root works", "H",
      "reads fail with INVALID_SCOPE 'root not found' (no stale index served as fresh); index(new root) recovers")
def dx20(ctx, c):
    name, r = seeded(ctx, "dx20")
    moved = r.path + "-moved"
    shutil.rmtree(moved, ignore_errors=True)
    shutil.move(r.path, moved)
    for tool, args in (("outline", {"repo": name, "path": "F1.java"}), ("search_symbols", {"repo": name, "query": "base"}),
                       ("analyze_impact", {"repo": name, "symbol": "F1"})):
        res = ctx.m.call(tool, args)
        c.expect(not res.ok and (res.data or {}).get("code") == "INVALID_SCOPE" and "root not found" in (res.msg or ""),
                 "%s: %s" % (tool, show(res)))
    ctx.m.call("index", {"repo": name, "root": moved})
    res = ctx.m.call("outline", {"repo": name, "path": "F1.java"})
    c.expect(res.ok and any(s["name"] == "F1" for s in res.data), "after re-index: %s" % show(res))


@case("DX08", "kill -9 mid-index, then re-index: no duplicates, index == stored", "H",
      "after restart the index completes with symbols == list_repos symbols")
def dx08(ctx, c):
    name = ctx.rname("dx08")
    r = Repo.create(name)
    for i in range(1200):
        r.write("p/C%04d.java" % i, java("p", "C%04d" % i, *["m%d" % k for k in range(8)]))
    r.commit("many")
    victim = ctx.server()
    victim.rpc("tools/call", {"name": "index", "arguments": {"repo": name, "root": r.path}}, timeout=2)
    victim.p.kill()
    res = ctx.m.call("index", {"repo": name, "root": r.path})
    repos = ctx.m.call("list_repos", {})
    stored = [x.get("symbols") for x in (repos.data or []) if x.get("repo") == name]
    c.expect(res.ok and stored == [10800], "index=%s stored=%s" % (show(res, 80), stored))


@case("DX09", "DB outage during a call: structured retryable error; recovery without restart", "H",
      "-32603 with data.code STORE_UNAVAILABLE + recovery, no SQL text; next call after the DB returns succeeds")
def dx09(ctx, c):
    pg = os.environ.get("DEVACT_PG", "dylext-devact-pg")
    if sh(["docker", "inspect", "-f", "{{.State.Running}}", pg], check=False).strip() != "true":
        raise Skip("no controllable postgres container %s" % pg)
    name, r = seeded(ctx, "dx09")
    sh(["docker", "stop", pg])
    try:
        res = ctx.m.call("outline", {"repo": name, "path": "F1.java"}, timeout=90)
    finally:
        sh(["docker", "start", pg])
        for _ in range(40):
            if sh(["docker", "exec", pg, "pg_isready", "-U", "dylext"], check=False).find("accepting") >= 0:
                break
            time.sleep(1)
    c.expect(not res.ok and res.code == -32603 and (res.data or {}).get("code") == "STORE_UNAVAILABLE"
             and "SELECT" not in (res.msg or ""), show(res))
    ok = False
    for _ in range(10):
        if ctx.m.call("outline", {"repo": name, "path": "F1.java"}).ok:
            ok = True
            break
        time.sleep(1)
    c.expect(ok, "no recovery within 10 s after the DB returned")


# ================================================================ GF: gap-fix regressions needing Sestacon
@case("GF05", "a renamed symbol is never returned by semantic search (S5.11c)", "H",
      "semantic search_symbols after a rename returns the new name, never the old one; embedding catches up")
def gf05(ctx, c):
    url = os.environ.get("DEVACT_EMBEDDER", "http://localhost:18080")
    try:
        import urllib.request
        req = urllib.request.Request(url + "/api/embed", data=b'{"texts":["ping"]}', method="POST",
                                     headers={"Content-Type": "application/json", "X-Roles": "indexer"})
        urllib.request.urlopen(req, timeout=10).read()
    except Exception as e:
        raise Skip("no embedder at %s: %s" % (url, e))
    m = ctx.server(extra=["--dylext.embedder.url=" + url, "--dylext.embedder.interval-ms=300",
                          "--dylext.embedder.quiet-ms=0"])
    name = ctx.rname("gf05")
    r = Repo.create(name)
    r.write("p/Orders.java", "package p;\npublic class Orders {\n  public void saveOrderToDatabase(String id) {}\n"
                             "  public int countItems() { return 0; }\n}\n")
    r.commit("orders")
    m.call("index", {"repo": name, "root": r.path})

    def semantic():
        res = m.call("search_symbols", {"repo": name, "query": "persist an order", "mode": "semantic", "topK": 5})
        return res.data if res.ok else {"hits": [], "limitations": [show(res)], "embedded": 0, "total": 1}

    def complete(d):
        return d.get("total") and d.get("embedded") == d.get("total")
    d = semantic()
    for _ in range(60):
        if complete(d):
            break
        time.sleep(1)
        d = semantic()
    c.expect(complete(d) and d["hits"] and d["hits"][0]["name"] == "saveOrderToDatabase", "before rename: %s" % d)
    replace_in(r, "p/Orders.java", "saveOrderToDatabase", "storeOrderInDatabase")
    r.commit("rename")
    d = semantic()
    c.expect("saveOrderToDatabase" not in [h["name"] for h in d["hits"]], "old name returned right after rename: %s" % d)
    for _ in range(60):
        if complete(d):
            break
        time.sleep(1)
        d = semantic()
    c.expect("storeOrderInDatabase" in [h["name"] for h in d["hits"]], "after catch-up: %s" % d)


# ================================================================ reporting / main
def write_report(path, results, meta):
    gaps = [(cs, c) for cs, st, c, dt in results if st == "GAP"]
    order = {"H": 0, "M": 1, "L": 2, "-": 3}
    gaps.sort(key=lambda x: (order.get(x[0]["sev"], 9), x[0]["id"]))
    counts = {}
    for _, st, _, _ in results:
        counts[st] = counts.get(st, 0) + 1
    out = ["# Developer-activity gap report", "",
           "Generated by `e2e/dev_activity.py` against Dylext `%s` on %s." % (meta["rev"], meta["when"]), "",
           "Plan and case catalog: [`DEV-ACTIVITY-TEST-PLAN.md`](DEV-ACTIVITY-TEST-PLAN.md).", "",
           "**Totals:** " + ", ".join("%s %d" % (k, counts[k]) for k in ("PASS", "GAP", "ERROR", "SKIP") if k in counts),
           "", "## Gaps (ranked by severity)", ""]
    if not gaps:
        out.append("_None found._")
    for cs, c in gaps:
        out.append("### %s — %s  (severity %s)" % (cs["id"], cs["title"], cs["sev"]))
        for want, got in c.fails:
            out.append("- **Desired:** %s" % want)
            out.append("- **Observed:** `%s`" % got.replace("`", "'"))
        for n in c.notes:
            out.append("- _note:_ %s" % n.replace("`", "'"))
        out.append("")
    out += ["## All cases", "", "| ID | Status | Sev | Activity |", "|---|---|---|---|"]
    for cs, st, c, dt in results:
        out.append("| %s | %s | %s | %s |" % (cs["id"], st, cs["sev"], cs["title"]))
    with io.open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")


@case("WF15", "workflow tools stay honest when the Python parser sidecar is down (INV-07)", "H",
      "a python symbol never indexed because its parser is unreachable must not read as 'no callers'")
def wf15(ctx, c):
    srv = ctx.server(extra=["--dylext.parsers.python=http://127.0.0.1:1"])
    name = ctx.rname("wf15")
    r = Repo.create(name)
    r.write("A.java", java("p", "A"))
    r.write("mod.py", "def pyfunc_1():\n    return 1\n")
    r.commit("init")
    res = srv.call("index", {"repo": name, "root": r.path})
    c.expect(res.ok and has_signal(res.data), "index gave no degraded signal: %s" % show(res))
    for tool, args in (("analyze_impact", {"repo": name, "symbol": "pyfunc_1"}),
                       ("explain_symbol", {"repo": name, "symbol": "pyfunc_1"})):
        out = srv.call(tool, args)
        text = json.dumps(out.data if out.ok else {"code": out.code, "msg": out.msg}, default=str)
        c.note("%s -> %s" % (tool, text[:300]))
        c.expect(("parser" in text) or ("degraded" in text) or ("not indexed" in text),
                 "%s gave no parser/degraded/not-indexed signal for an unparsed python symbol" % tool)


@case("WF16", "a canonical repo:// symbol_uri is accepted wherever a symbolId is (S2.7)", "M",
      "get_digest/impact_of/analyze_impact by URI answer like by legacy id; unknown URI is INVALID_SCOPE")
def wf16(ctx, c):
    name, r = _callers_repo(ctx, "wf16", 2)
    tgt = [s for s in sids(ctx.m, name, "hot") if "Target#hot" in s][0]
    path, sym = tgt.split(":", 2)[1], tgt.split(":", 2)[2]
    uri = "repo://%s/%s#%s" % (name, path, sym)
    for tool in ("get_digest", "impact_of"):
        a, b = ctx.m.call(tool, {"symbolId": tgt}), ctx.m.call(tool, {"symbolId": uri})
        c.expect(b.ok and a.data == b.data, "%s by uri differs: %s" % (tool, show(b)))
    a, b = ctx.m.call("analyze_impact", {"symbolId": tgt}), ctx.m.call("analyze_impact", {"symbolId": uri})
    c.expect(b.ok and a.data["payload"] == b.data["payload"], "analyze_impact by uri differs: %s" % show(b))
    bad = ctx.m.call("get_digest", {"symbolId": "repo://%s/nope/X.java#X" % name})
    c.expect(not bad.ok and bad.code == -32001 and "unknown symbol_uri" in (bad.msg or ""), show(bad))


@case("WF17", "a type used only as a parameter/field type is in its blast radius (S2.12, F-041)", "H",
      "analyze_impact on the type lists the referencing declarations as potential_impact")
def wf17(ctx, c):
    name = ctx.rname("wf17")
    r = Repo.create(name)
    r.write("p/Model.java", "package p;\npublic class Model { public Model() {} }\n")
    r.write("p/Svc.java", "package p;\npublic class Svc { private Model held;\n  void take(Model m) {} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    res = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Model"})
    c.expect(res.ok, show(res))
    if res.ok:
        syms = {e.get("sym") for e in res.data["payload"]["evidence"]}
        c.expect({"Svc#held", "Svc#take(Model)"} <= syms, "type users missing: %s" % sorted(syms))
        c.expect(res.data["payload"].get("certainty") == "potential_impact", show(res))


@case("WF18", "an ambiguous name lists the types first and a listed id passed back as symbol works (F-042)", "M",
      "two same-named classes with constructors: both class ids are listed; retrying with one of them succeeds")
def wf18(ctx, c):
    name = ctx.rname("wf18")
    r = Repo.create(name)
    for pkg in ("a", "b"):
        ctors = "  public Dup() {}\n  public Dup(int a) {}\n  public Dup(int a, int b) {}\n"
        r.write("%s/Dup.java" % pkg, "package %s;\npublic class Dup {\n%s}\n" % (pkg, ctors))
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    amb = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Dup"})
    msg = amb.msg or ""
    want = ["%s:%s/Dup.java:%s.Dup" % (name, p, p) for p in ("a", "b")]
    c.expect(not amb.ok and all(w + "," in msg + "," for w in want), "types not listed: %s" % msg[:300])
    retry = ctx.m.call("analyze_impact", {"repo": name, "symbol": want[0]})
    c.expect(retry.ok, "retry with a listed id failed: %s" % show(retry))


@case("WF19", "an uncommitted edit is visible to reads with the default dirty-tree overlay (S2.9)", "M",
      "a new caller saved but not committed appears in impact_of; reverting it removes it again")
def wf19(ctx, c):
    name, r = _callers_repo(ctx, "wf19", 1)
    tgt = _hot(ctx.m, name)
    r.write("Dirty.java", "package p;\npublic class Dirty { public void d(){ new Target().hot(); } }\n")
    time.sleep(2.2)   # the overlay's working-tree check is rate-limited to once per 2 s per repo
    got = ctx.m.call("impact_of", {"symbolId": tgt})
    callers = got.data.get("callers", []) if got.ok else []
    c.expect(any("Dirty" in x for x in callers), "uncommitted caller not visible: %s" % callers)
    os.remove(os.path.join(r.path, "Dirty.java"))
    time.sleep(2.2)
    got = ctx.m.call("impact_of", {"symbolId": tgt})
    callers = got.data.get("callers", []) if got.ok else []
    c.expect(not any("Dirty" in x for x in callers), "reverted edit still visible: %s" % callers)


@case("GF01", "verify_symbols as the first call after a commit sees the new HEAD (S5.1, F-054)", "H",
      "a renamed method is exists=false, its new name exists=true, revision = new HEAD, stalenessStatus fresh")
def gf01(ctx, c):
    name, r = _callers_repo(ctx, "gf01", 1)
    r.write("Target.java", "package p;\npublic class Target { public void renamedHot(){} }\n")
    r.commit("rename hot")
    head = r.git("rev-parse", "HEAD").strip()
    old = "%s:Target.java:p.Target#hot()" % name
    new = "%s:Target.java:p.Target#renamedHot()" % name
    got = ctx.m.call("verify_symbols", {"ids": [old, new]})
    checks = got.data.get("symbols", []) if got.ok else []
    c.expect([x.get("exists") for x in checks] == [False, True], "stale verify: %s" % show(got))
    c.expect(got.ok and got.data.get("revision") == head, "revision not new HEAD: %s" % show(got))
    c.expect(got.ok and got.data.get("stalenessStatus") == "fresh", "staleness: %s" % show(got))


@case("GF06", "repo:// URIs of a path with '#', '%' and spaces round-trip; results carry version and trace (S5.29)", "M",
      "v2 get_digest emits the encoded URI, feeding it back resolves the id; contractVersion 1 by default; traceId on request")
def gf06(ctx, c):
    name = ctx.rname("gf06")
    r = Repo.create(name)
    r.write("a dir#1/U 1%.java", "package p;\npublic class U { void u() {} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    sid = "%s:a dir#1/U 1%%.java:p.U#u()" % name
    uri = "repo://%s/a%%20dir%%231/U%%201%%25.java#p.U#u()" % name
    v2 = ctx.m.call("get_digest", {"symbolId": sid, "contractVersion": 2})
    c.expect(v2.ok and uri in json.dumps(v2.data), "v2 uri not encoded: %s" % show(v2))
    back = ctx.m.call("get_digest", {"symbolId": uri})
    c.expect(back.ok and uri in json.dumps(back.data), "uri did not resolve: %s" % show(back))
    raw = ctx.m.rpc("tools/call", {"name": "languages", "arguments": {"includeTrace": True}})
    res = (raw or {}).get("result", {})
    c.expect(res.get("contractVersion") == 2 and len(res.get("traceId") or "") >= 16, "version/trace: %s" % res)


@case("GF07", "analyze_impact depth 2 adds callers of callers; omitted.more is pageable (S5.36)", "M",
      "d=2 row for the caller's caller, callerCount = impact_of callers, get_evidence accepts the eA..eB range")
def gf07(ctx, c):
    name = ctx.rname("gf07")
    r = Repo.create(name)
    r.write("T.java", "public class T { public void hot() {} public void cold() {} }\n")
    r.write("A.java", "public class A { void a(T t) { t.cold(); } }\n")
    r.write("B.java", "public class B { void b(A x) { x.a(null); } }\n")
    r.write("Many.java", "public class Many {\n%s}\n" % "".join(
        "  void m%d(T t) { t.hot(); }\n" % i for i in range(125)))
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    cold = "%s:T.java:T#cold()" % name
    got = ctx.m.call("analyze_impact", {"symbolId": cold, "depth": 2})
    p = got.data.get("payload", {}) if got.ok else {}
    deep = [e for e in p.get("evidence", []) if e.get("d") == 2]
    c.expect(got.ok and any("B#b" in e.get("sym", "") for e in deep), "no d=2 row for B#b: %s" % show(got))
    hot = "%s:T.java:T#hot()" % name
    got = ctx.m.call("analyze_impact", {"symbolId": hot, "limit": 20})
    p = got.data.get("payload", {}) if got.ok else {}
    callers = ctx.m.call("impact_of", {"symbolId": hot})
    n = len(callers.data.get("callers", [])) if callers.ok else -1
    c.expect(p.get("callerCount") == n, "callerCount %s != impact_of %s" % (p.get("callerCount"), n))
    more = [o.get("more") for o in got.data.get("omitted", []) if o.get("category") == "caller" and o.get("more")]
    c.expect(more, "no omitted.more range: %s" % show(got))
    if more:
        page = ctx.m.call("get_evidence", {"analysisId": got.data.get("analysisId"), "evidenceIds": [more[0]]})
        rows = page.data.get("payload", {}).get("evidence", []) if page.ok else []
        c.expect(page.ok and rows, "range page empty: %s" % show(page))


@case("GF08", "relationship edges: tests, overrides, routes reach analyze_impact and review_change (S5.28 part 3)", "M",
      "nominal test row is potential, endpoints listed, review flags an unupdated overrider and a re-routed handler")
def gf08(ctx, c):
    name = ctx.rname("gf08")
    r = Repo.create(name)
    r.write("src/main/java/p/Port.java", "package p;\npublic interface Port {\n  String fetch(String q);\n}\n")
    r.write("src/main/java/p/Impl.java", "package p;\npublic class Impl implements Port {\n"
            "  @Override\n  public String fetch(String q) { return q; }\n}\n")
    api = ("package p;\n@RequestMapping(\"/api\")\npublic class Api {\n  @GetMapping(\"/x\")\n"
           "  public String x() { return \"\"; }\n}\n")
    r.write("src/main/java/p/Api.java", api)
    r.write("src/test/java/p/ImplTest.java", "package p;\nclass ImplTest {\n  void t() {}\n}\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    impl = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Impl"})
    rows = impl.data.get("payload", {}).get("evidence", []) if impl.ok else []
    c.expect(any(e.get("sym") == "ImplTest" and e.get("cert") == "potential_impact" for e in rows),
             "no potential ImplTest row: %s" % show(impl))
    a = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Api"})
    c.expect(a.ok and a.data.get("payload", {}).get("endpoints") == ["GET /api/x"], "endpoints: %s" % show(a))
    r.write("src/main/java/p/Port.java", "package p;\npublic interface Port {\n  String fetch(String q, int n);\n}\n")
    r.write("src/main/java/p/Api.java", api.replace('"/x"', '"/y"'))
    got = ctx.m.call("review_change", {"repo": name})
    rules = [f.get("ruleId") for f in got.data.get("payload", {}).get("findings", [])] if got.ok else []
    c.expect("dylext.override_contract" in rules and "dylext.endpoint_changed" in rules, "rules: %s" % rules)


@case("BRK01", "break: an overloaded name via analyze_impact {repo,symbol} lists candidates, an id from the list works", "M",
      "two same-named methods -> INVALID_SCOPE with candidates; passing one listed id back answers for that overload")
def brk01(ctx, c):
    name = ctx.rname("brk01")
    r = Repo.create(name)
    r.write("A.java", "package p;\npublic class A { public void go(int x){} }\n")
    r.write("B.java", "package p;\npublic class B { public void go(String s){} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    amb = ctx.m.call("analyze_impact", {"repo": name, "symbol": "go"})
    cands = re.findall(r"[\w.-]+:[\w/.]+:[\w.]+#go\([^)]*\)", amb.msg or "")
    c.expect(not amb.ok and "go" in (amb.msg or ""), "ambiguous name answered: %s" % show(amb))
    if cands:
        one = ctx.m.call("analyze_impact", {"repo": name, "symbol": cands[0]})
        c.expect(one.ok, "listed id rejected: %s" % show(one))


@case("BRK02", "break: a workspacePath that escapes the repo through a symlink is rejected", "H",
      "symlink inside the repo pointing outside -> INVALID_SCOPE, never resolved to another repo")
def brk02(ctx, c):
    name, r = _callers_repo(ctx, "brk02", 1)
    outside = tempfile.mkdtemp(prefix="tester-brk02-")
    os.symlink(outside, os.path.join(r.path, "escape"))
    got = ctx.m.call("analyze_impact", {"workspacePath": os.path.join(r.path, "escape"), "symbol": "hot"})
    c.expect(not got.ok, "symlink escape accepted: %s" % show(got))


@case("BRK03", "break: tokenBudget 1 is BUDGET_EXCEEDED, a huge budget returns everything", "M",
      "budget 1 -> error code BUDGET_EXCEEDED (-32003 family); budget 10^9 -> complete, nothing omitted")
def brk03(ctx, c):
    name, r = _callers_repo(ctx, "brk03", 3)
    sid = legacy_id(_hot(ctx.m, name))
    tiny = ctx.m.call("analyze_impact", {"symbolId": sid, "tokenBudget": 1})
    c.expect(not tiny.ok and "budget" in (tiny.msg or "").lower(), "budget 1: %s" % show(tiny))
    huge = ctx.m.call("analyze_impact", {"symbolId": sid, "tokenBudget": 1000000000})
    c.expect(huge.ok and huge.data.get("status") == "complete" and not huge.data.get("omitted"),
             "huge budget: %s" % show(huge))


@case("BRK04", "break: a workflow call while an index of the same repo runs is partial, not wrong", "H",
      "analyze_impact during a concurrent index returns ok with status complete or partial+index_partial")
def brk04(ctx, c):
    name, r = _callers_repo(ctx, "brk04", 2)
    for i in range(400):
        r.write("Gen%d.java" % i, "package p;\npublic class Gen%d { void g(){ new Target().hot(); } }\n" % i)
    r.commit("many")
    other = ctx.server()
    t = threading.Thread(target=lambda: other.call("index", {"repo": name, "root": r.path}))
    t.start()
    time.sleep(0.5)
    sid = legacy_id(_hot(ctx.m, name))
    got = ctx.m.call("analyze_impact", {"symbolId": sid})
    t.join()
    after = ctx.m.call("analyze_impact", {"symbolId": sid})
    lim = got.data.get("limitations", []) if got.ok else []
    n_during = got.data.get("payload", {}).get("callerCount") if got.ok else None
    n_after = after.data.get("payload", {}).get("callerCount") if after.ok else None
    flagged = "index_partial" in lim or "staleness_unverified" in lim
    c.expect(got.ok and (n_during == n_after or flagged),
             "during index: callerCount %s of %s, limitations %s (incomplete and not flagged)" % (n_during, n_after, lim))


@case("BRK05", "break: a symbol with zero callers is complete with no rows and callerCount 0", "M",
      "status complete, evidence [], callerCount 0, no limitation")
def brk05(ctx, c):
    name = ctx.rname("brk05")
    r = Repo.create(name)
    r.write("Lonely.java", "package p;\npublic class Lonely { public void alone(){} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    got = ctx.m.call("analyze_impact", {"repo": name, "symbol": "alone"})
    p = got.data.get("payload", {}) if got.ok else {}
    c.expect(got.ok and got.data.get("status") == "complete" and p.get("evidence") == []
             and p.get("callerCount") == 0, "zero callers: %s" % show(got))


@case("BRK06", "break: a class used only through its interface shows the users as via_interface", "H",
      "Impl has no direct caller; a Port field user is a via_interface row, potential")
def brk06(ctx, c):
    name = ctx.rname("brk06")
    r = Repo.create(name)
    r.write("p/Port.java", "package p;\npublic interface Port { void put(String k); }\n")
    r.write("p/Impl.java", "package p;\npublic class Impl implements Port { public void put(String k){} }\n")
    r.write("p/User.java", "package p;\npublic class User { private Port port; void u(){ port.put(\"k\"); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    got = ctx.m.call("analyze_impact", {"repo": name, "symbol": "Impl"})
    rows = got.data.get("payload", {}).get("evidence", []) if got.ok else []
    c.expect(any(e.get("cat") == "via_interface" and "User" in e.get("sym", "") for e in rows),
             "no via_interface User row: %s" % show(got))


@case("F050LIVE", "a real sync longer than max-wait-ms returns within the bound with staleness_unverified (S1.20)", "H",
      "max-wait 100 ms, 600 changed files: the first read is fast and stale; after the sync it is fresh")
def f050live(ctx, c):
    m = ctx.server(extra=["--dylext.freshness.max-wait-ms=100"])
    name, r = _callers_repo(ctx, "f050", 2, server=m)
    for i in range(600):
        r.write("Big%d.java" % i, "package p;\npublic class Big%d { void b%d(){ new Target().hot(); } }\n" % (i, i))
    r.commit("big")
    sid = "%s:Target.java:p.Target#hot()" % name
    t0 = time.time()
    first = m.call("analyze_impact", {"symbolId": sid})
    took = time.time() - t0
    c.expect(first.ok and "staleness_unverified" in first.data.get("limitations", []),
             "first read not flagged stale: %s" % show(first))
    c.expect(took < 5, "first read took %.1fs (bound 100 ms + overhead)" % took)
    fresh = None
    for _ in range(120):
        fresh = m.call("analyze_impact", {"symbolId": sid})
        if fresh.ok and "staleness_unverified" not in fresh.data.get("limitations", []):
            break
        time.sleep(0.5)
    c.expect(fresh is not None and fresh.ok and "staleness_unverified" not in fresh.data.get("limitations", []),
             "never fresh again: %s" % show(fresh))


@case("RD01", "owner + reader on one store: the reader reads, never writes, and reports staleness (S4.10)", "H",
      "reader outline ok; index/sync rejected; symbol count unchanged; a new commit -> reader staleness_unverified")
def rd01(ctx, c):
    name, r = _callers_repo(ctx, "rd01", 2)
    reader = ctx.server(extra=["--dylext.store.role=reader"])
    out = reader.call("outline", {"repo": name, "path": "Target.java"})
    c.expect(out.ok, "reader outline: %s" % show(out))
    before = ctx.m.call("repo_overview", {"repo": name})
    for tool in ("index", "sync"):
        w = reader.call(tool, {"repo": name, "root": r.path})
        c.expect(not w.ok, "reader %s accepted: %s" % (tool, show(w)))
    r.write("Late.java", "package p;\npublic class Late { void l(){ new Target().hot(); } }\n")
    r.commit("late")
    stale = reader.call("analyze_impact", {"symbolId": "%s:Target.java:p.Target#hot()" % name})
    c.expect(stale.ok and "staleness_unverified" in stale.data.get("limitations", []),
             "reader not stale after a new commit: %s" % show(stale))
    after = reader.call("repo_overview", {"repo": name})
    count = lambda x: (x.data or {}).get("symbols") if x.ok else None
    c.expect(count(before) == count(after), "reader changed the store: %s -> %s" % (count(before), count(after)))


@case("GF09", "real rule-file layouts are discovered and scoped (S4.3, UC-G19.7)", "M",
      "real AGENTS.md/CLAUDE.md (root + nested), .github/instructions applyTo, copilot-instructions: scope per changed file")
def gf09(ctx, c):
    name = ctx.rname("gf09")
    r = Repo.create(name)
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    real_agents = open(os.path.join(os.path.dirname(here), "golang-log-api", "AGENTS.md")).read() \
        if os.path.isfile(os.path.join(os.path.dirname(here), "golang-log-api", "AGENTS.md")) else open(
            os.path.join(here, "AGENTS.md")).read()
    r.write("AGENTS.md", real_agents)
    r.write("CLAUDE.md", open(os.path.join(here, "CLAUDE.md")).read())
    r.write("svc/AGENTS.md", "# Service\n- setup notes, not a rule\n## Review\n- Every public method in svc logs its input.\n")
    r.write(".github/instructions/java.instructions.md",
            "---\napplyTo: \"**/*.java\"\n---\n- Java code must not use System.out.\n")
    r.write(".github/copilot-instructions.md", "# Team guide\n## Review checklist\n- Keep functions short.\n")
    r.write("svc/A.java", "package svc;\npublic class A { public void a(){} }\n")
    r.write("other/B.java", "package other;\npublic class B { public void b(){} }\n")
    r.write("other/notes.md", "notes\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    r.write("svc/A.java", "package svc;\npublic class A { public void a(){ int x = 1; } }\n")
    r.write("other/B.java", "package other;\npublic class B { public void b(){ int y = 2; } }\n")
    r.write("other/notes.md", "notes 2\n")
    got = ctx.m.call("review_change", {"repo": name})
    rules = got.data.get("payload", {}).get("rules", []) if got.ok else []
    files_of = lambda src: sorted({f for x in rules if (x.get("source") or "").split(":")[0] == src
                                   for f in x.get("files", [])})
    c.notes.append("rule sources: %s" % sorted({(x.get("source") or "").split(":")[0] for x in rules}))
    c.expect("svc/A.java" in files_of("svc/AGENTS.md") and "other/B.java" not in files_of("svc/AGENTS.md"),
             "nested AGENTS.md scope: %s" % files_of("svc/AGENTS.md"))
    java = files_of(".github/instructions/java.instructions.md")
    c.expect("svc/A.java" in java and "other/B.java" in java and "other/notes.md" not in java,
             "applyTo scope: %s" % java)
    c.expect(len(files_of(".github/copilot-instructions.md")) >= 2, "global guide scope: %s"
             % files_of(".github/copilot-instructions.md"))
    # real AGENTS.md/CLAUDE.md files have no "Review" section, so (S4.3) they contribute no checkable rule
    c.expect(not files_of("AGENTS.md") and not files_of("CLAUDE.md"), "guide text outside a Review section became "
             "rules: %s" % [x.get("source") for x in rules])
    c.expect(len([x for x in rules if (x.get("source") or "").startswith("svc/AGENTS.md")]) == 1,
             "only the Review item of svc/AGENTS.md is a rule: %s" % [x.get("text") for x in rules])


SEMGREP = os.environ.get("DYLEXT_E2E_SEMGREP", "/tmp/tester-semgrep/bin/semgrep")


@case("GF10", "extended review runs a real SARIF analyzer (semgrep, local rules) end to end (S4.4, UC-G19.8)", "M",
      "a known System.out finding in a changed line comes back as an analyzer finding; SKIP when semgrep is absent")
def gf10(ctx, c):
    if not os.access(SEMGREP, os.X_OK):
        raise Skip("semgrep not installed at %s (pip install semgrep from the mirror)" % SEMGREP)
    rules = os.path.join(WORK, "gf10-rule.yml")
    with open(rules, "w") as f:
        f.write("rules:\n  - id: no-system-out\n    pattern: System.out.println(...)\n"
                "    message: use a logger\n    languages: [java]\n    severity: WARNING\n")
    m = ctx.server(extra=["--dylext.diagnostics.command=%s,--config,%s,--sarif,--metrics=off,"
                          "--disable-version-check,-q,{files}" % (SEMGREP, rules),
                          "--dylext.diagnostics.timeout=PT120S"])
    name = ctx.rname("gf10")
    r = Repo.create(name)
    r.write("src/A.java", "package p;\npublic class A {\n  void a() {\n  }\n}\n")
    r.commit("init")
    m.call("index", {"repo": name, "root": r.path})
    r.write("src/A.java", "package p;\npublic class A {\n  void a() {\n    System.out.println(\"x\");\n  }\n}\n")
    got = m.call("review_change", {"repo": name, "executionMode": "extended"})
    fs = got.data.get("payload", {}).get("findings", []) if got.ok else []
    c.expect(any("no-system-out" in (f.get("ruleId") or "") and f.get("startLine") == 4 for f in fs),
             "no semgrep finding at line 4: %s" % show(got))


@case("RD02", "a reader on a branch the owner never indexes says branch_not_indexed (S5.30 UC-G30.6)", "M",
      "owner indexes main; the reader's checkout is on feature -> limitation branch_not_indexed, not only staleness")
def rd02(ctx, c):
    name, r = _callers_repo(ctx, "rd02", 1)
    other = tempfile.mkdtemp(prefix="tester-rd02-")
    subprocess.check_call(["git", "clone", "-q", r.path, other])
    subprocess.check_call(["git", "-C", other, "checkout", "-q", "-b", "feature"])
    reader = ctx.server(extra=["--dylext.store.role=reader", "--dylext.reader.root.%s=%s" % (name, other)])
    got = reader.call("analyze_impact", {"symbolId": "%s:Target.java:p.Target#hot()" % name})
    c.expect(got.ok and "branch_not_indexed" in got.data.get("limitations", []),
             "no branch_not_indexed: %s" % show(got))


@case("DX01", "search_symbols with SQL/regex metacharacters and a 10 KB query (S5.18 UC-G18.1)", "H",
      "%, _, quotes and regex characters match literally (no SQL error); a 10 KB query is -32602")
def dx01(ctx, c):
    name = ctx.rname("dx01")
    r = Repo.create(name)
    r.write("A.java", "package p;\npublic class A { void percent_one(){} void percentXone(){} void q(){} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    for q in ("%", "_", "'", "\"", "a'; DROP TABLE symbols; --", ".*", "[a-z]+", "\\", "percent_one"):
        got = ctx.m.call("search_symbols", {"repo": name, "query": q})
        c.expect(got.ok, "query %r failed: %s" % (q, show(got)))
    lit = ctx.m.call("search_symbols", {"repo": name, "query": "percent_one"})
    names_ = [x.get("name") for x in (lit.data if lit.ok else [])]
    c.expect("percent_one" in names_ and "percentXone" not in names_, "'_' is a wildcard: %s" % names_)
    big = ctx.m.call("search_symbols", {"repo": name, "query": "x" * 10240})
    c.expect(not big.ok and big.code == -32602, "10 KB query: %s" % show(big))


@case("DX02", "pathPrefix traversal is rejected; unicode, spaces and deep paths work (S5.18 UC-G18.2, DX17)", "H",
      "'..', absolute and backslash prefixes -> -32602 or empty; a unicode/space/deep path is found")
def dx02(ctx, c):
    name = ctx.rname("dx02")
    r = Repo.create(name)
    deep = "/".join("d%d" % i for i in range(30))
    r.write("src/\u00fcber dir/Ö.java", "package p;\npublic class Uml { void umlautMethod(){} }\n")
    r.write(deep + "/Deep.java", "package p;\npublic class Deep { void deepMethod(){} }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    for bad in ("../", "../../etc", "/etc", "..\\..\\x", "src/../.."):
        got = ctx.m.call("search_symbols", {"repo": name, "query": "Method", "pathPrefix": bad})
        c.expect((not got.ok) or got.data == [], "prefix %r leaked: %s" % (bad, show(got)))
    u = ctx.m.call("search_symbols", {"repo": name, "query": "umlautMethod", "pathPrefix": "src/\u00fcber dir"})
    c.expect(u.ok and any(x.get("name") == "umlautMethod" for x in u.data), "unicode/space prefix: %s" % show(u))
    o = ctx.m.call("outline", {"repo": name, "path": "src/\u00fcber dir/Ö.java"})
    c.expect(o.ok, "unicode outline: %s" % show(o))
    d = ctx.m.call("outline", {"repo": name, "path": deep + "/Deep.java"})
    c.expect(d.ok, "deep outline: %s" % show(d))


@case("DX05", "a symlinked directory and a symlink loop: indexing terminates and never leaves the root (S5.18)", "H",
      "index returns; a link to a directory outside the root is not indexed; the loop does not hang")
def dx05(ctx, c):
    name = ctx.rname("dx05")
    r = Repo.create(name)
    r.write("src/In.java", "package p;\npublic class In { void inside(){} }\n")
    outside = tempfile.mkdtemp(prefix="tester-dx05-")
    with open(os.path.join(outside, "Out.java"), "w") as f:
        f.write("package p;\npublic class Out { void outside(){} }\n")
    os.symlink(outside, os.path.join(r.path, "src", "ext"))
    os.symlink(os.path.join(r.path, "src"), os.path.join(r.path, "src", "loop"))
    r.commit("init")
    t0 = time.time()
    got = ctx.m.call("index", {"repo": name, "root": r.path}, timeout=120)
    c.expect(got.ok and time.time() - t0 < 60, "index did not finish: %s" % show(got))
    c.expect(has_exact(ctx.m, name, "inside"), "own file not indexed")
    c.expect(not has_exact(ctx.m, name, "outside"), "a file outside the root was indexed through a symlink")


@case("DX06", "a git submodule: listed, reported, and its files handled as documented (S5.18 UC-G18.4)", "M",
      "the submodule's files are skipped (not indexed) and working_changes does not fail on it")
def dx06(ctx, c):
    sub = Repo.create(ctx.rname("dx06s"))
    sub.write("Sub.java", "package s;\npublic class Sub { void inSub(){} }\n")
    sub.commit("sub")
    name = ctx.rname("dx06")
    r = Repo.create(name)
    r.write("Main.java", "package p;\npublic class Main { void inMain(){} }\n")
    r.commit("init")
    subprocess.check_call(["git", "-C", r.path, "-c", "protocol.file.allow=always", "submodule", "add", "-q",
                           sub.path, "lib"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    r.commit("add submodule")
    got = ctx.m.call("index", {"repo": name, "root": r.path})
    c.expect(got.ok and has_exact(ctx.m, name, "inMain"), "parent not indexed: %s" % show(got))
    c.notes.append("submodule symbol indexed: %s" % has_exact(ctx.m, name, "inSub"))
    w = ctx.m.call("working_changes", {"repo": name})
    c.expect(w.ok, "working_changes with a submodule: %s" % show(w))


@case("DX10", "MCP protocol edge cases on stdio: bad JSON, unknown method, missing params, id types, notifications", "H",
      "parse error -32700 with id null; unknown method -32601; ids echoed as given; a notification gets no response")
def dx10(ctx, c):
    m = ctx.server()
    bad = m.raw("{not json")
    c.expect(bad is not None and bad.get("error", {}).get("code") == -32700, "bad JSON: %s" % bad)
    unk = m.raw(json.dumps({"jsonrpc": "2.0", "id": 7, "method": "no/such"}))
    c.expect(unk is not None and unk.get("error", {}).get("code") == -32601 and unk.get("id") == 7, "unknown: %s" % unk)
    nop = m.raw(json.dumps({"jsonrpc": "2.0", "id": 8, "method": "tools/call"}))
    c.expect(nop is not None and nop.get("error", {}).get("code") == -32602, "missing params: %s" % nop)
    for ident in ("abc", 12345678901, 0):
        r_ = m.raw(json.dumps({"jsonrpc": "2.0", "id": ident, "method": "tools/list"}))
        c.expect(r_ is not None and r_.get("id") == ident, "id %r not echoed: %s" % (ident, r_ and r_.get("id")))
    note = m.raw(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}), timeout=2)
    c.expect(note is None, "a notification got a response: %s" % note)
    after = m.raw(json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/list"}))
    c.expect(after is not None and after.get("id") == 9, "server unusable after the edge cases: %s" % after)


@case("DX11", "session caps and isolation: 10k facts, unicode, empty what, another caller's id (S5.18 UC-G18.6)", "M",
      "facts are capped (oldest dropped, count bounded), unicode round-trips, empty what is -32602")
def dx11(ctx, c):
    s_ = ctx.m.call("session_start", {"task": "dx11 \u00e9t\u00e9 \u2713"})
    sid = (s_.data or {}).get("id") if s_.ok else None
    c.expect(bool(sid), "session_start: %s" % show(s_))
    if not sid:
        return
    empty = ctx.m.call("session_fact", {"id": sid, "what": ""})
    c.expect(not empty.ok and empty.code == -32602, "empty what: %s" % show(empty))
    for i in range(1200):
        ctx.m.call("session_fact", {"id": sid, "what": "fact %d \u2603" % i})
    rec = ctx.m.call("session_recall", {"id": sid, "full": True})
    facts = (rec.data or {}).get("facts", []) if rec.ok else []
    c.expect(rec.ok and 0 < len(facts) <= 1000, "facts not capped: %d" % len(facts))
    c.expect(any("\u2603" in json.dumps(f, ensure_ascii=False) for f in facts), "unicode lost")
    c.expect("dx11 \u00e9t\u00e9" in json.dumps(rec.data, ensure_ascii=False), "unicode task lost")


@case("DX14", "recent/working_changes with binary diffs and CRLF-only changes (S5.18 UC-G18.7)", "M",
      "binary changes are listed without content; a CRLF-only change is reported as such (not as a code change)")
def dx14(ctx, c):
    name = ctx.rname("dx14")
    r = Repo.create(name)
    r.write("A.java", "package p;\npublic class A {\n  void a(){}\n}\n")
    r.write("img.bin", b"\x00\x01\x02" * 100, binary=True)
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    r.write("A.java", "package p;\r\npublic class A {\r\n  void a(){}\r\n}\r\n")
    r.write("img.bin", b"\x03\x04" * 100, binary=True)
    w = ctx.m.call("working_changes", {"repo": name})
    c.expect(w.ok, "working_changes: %s" % show(w))
    text = json.dumps(w.data if w.ok else {})
    c.expect("img.bin" in text, "binary change missing: %s" % text[:300])
    c.notes.append("CRLF-only entry: %s" % [x for x in (w.data or []) if "A.java" in json.dumps(x)][:1])
    rc = ctx.m.call("recent_changes", {"repo": name})
    c.expect(rc.ok, "recent_changes: %s" % show(rc))


DYLEXT_HTTP = os.environ.get("DYLEXT_E2E_HTTP", "http://localhost:18090/mcp")


@case("DX22", "HTTP /mcp: notifications, batch arrays, wrong content type, huge body, concurrent calls (S5.18)", "M",
      "no 500 for any; notification 202/204 without body; batch answered or rejected cleanly; huge body 413")
def dx22(ctx, c):
    try:
        import urllib.request as ur
        import urllib.error as ue
    except ImportError:
        raise Skip("urllib missing")

    def post(body, ctype="application/json"):
        req = ur.Request(DYLEXT_HTTP, data=body if isinstance(body, bytes) else body.encode(), method="POST")
        req.add_header("Content-Type", ctype)
        try:
            with ur.urlopen(req, timeout=30) as resp:
                return resp.status, resp.read().decode("utf-8", "replace")
        except ue.HTTPError as e:
            return e.code, e.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            return -1, str(e)

    st, _ = post(json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/list"}))
    if st == -1:
        raise Skip("no HTTP server at %s" % DYLEXT_HTTP)
    for label, body, ctype in (
            ("notification", json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}), "application/json"),
            ("batch", json.dumps([{"jsonrpc": "2.0", "id": 1, "method": "tools/list"}]), "application/json"),
            ("text/plain", json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/list"}), "text/plain"),
            ("bad JSON", "{oops", "application/json"),
            ("huge", "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\",\"params\":{\"x\":\""
             + "y" * (12 * 1024 * 1024) + "\"}}", "application/json")):
        st, text = post(body, ctype)
        c.notes.append("%s -> %s %s" % (label, st, text[:80].replace("\n", " ")))
        c.expect(st != 500 and st != -1, "%s answered %s: %s" % (label, st, text[:200]))
    results = []
    threads = [threading.Thread(target=lambda: results.append(post(json.dumps(
        {"jsonrpc": "2.0", "id": 4, "method": "tools/list"}))[0])) for _ in range(20)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    c.expect(results.count(200) == 20, "concurrent calls: %s" % results)


def _files_repo(ctx, cid):
    name = ctx.rname(cid)
    r = Repo.create(name)
    r.write("pom.xml", "<project>\n  <artifactId>demo</artifactId>\n</project>\n")
    r.write("src/main/resources/application.yml", "server:\n  port: 8080\n")
    r.write("db/V1__init.sql", "CREATE TABLE a (id INT);\nDELETE FROM a\n  WHERE id = 1;\n")
    r.write("docs/GUIDE.md", "# Guide\n## Deleting\nNever DELETE rows by hand.\n")
    r.write("src/main/java/p/Svc.java", "package p;\npublic class Svc {\n  void purge() {\n    repo.deleteAll();\n  }\n}\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    return name, r


@case("AT01", "non-code files are searchable: XML, YAML, SQL, Markdown (S5.34 UC-G34.1)", "H",
      "search_text finds a SQL statement, a YAML key and a Markdown line with their sections")
def at01(ctx, c):
    name, r = _files_repo(ctx, "at01")
    got = ctx.m.call("search_text", {"repo": name, "query": "DELETE"})
    hits = (got.data or {}).get("hits", []) if got.ok else []
    c.expect(any(h["path"] == "db/V1__init.sql" and h["section"] == "DELETE FROM a" for h in hits), show(got))
    c.expect(any(h["path"] == "docs/GUIDE.md" and h["section"] == "Deleting" for h in hits), show(got))
    y = ctx.m.call("search_text", {"repo": name, "query": "port"})
    c.expect(y.ok and any(h["section"] == "server" for h in y.data.get("hits", [])), show(y))


@case("AT02", "find_files by substring, file-name glob and path glob (S5.34 UC-G34.2)", "M",
      "'application' and '*.yml' find the YAML; 'src/**/*.java' finds the Java file; pom.xml by name")
def at02(ctx, c):
    name, r = _files_repo(ctx, "at02")
    for pattern, want in (("application", "src/main/resources/application.yml"),
                          ("*.yml", "src/main/resources/application.yml"),
                          ("src/**/*.java", "src/main/java/p/Svc.java"), ("pom.xml", "pom.xml")):
        got = ctx.m.call("find_files", {"repo": name, "pattern": pattern})
        c.expect(got.ok and want in got.data.get("files", []), "%s: %s" % (pattern, show(got)))


@case("AT03", "read_file returns verbatim lines with the revision; traversal is rejected (S5.34 UC-G34.3)", "H",
      "lines 2..3 of the SQL file verbatim (with the ;); revision is the HEAD sha; '../x' is INVALID_SCOPE")
def at03(ctx, c):
    name, r = _files_repo(ctx, "at03")
    got = ctx.m.call("read_file", {"repo": name, "path": "db/V1__init.sql", "from": 2, "to": 3})
    head = subprocess.check_output(["git", "-C", r.path, "rev-parse", "HEAD"]).decode().strip()
    c.expect(got.ok and got.data.get("text") == "DELETE FROM a\n  WHERE id = 1;",
             "text %r" % (got.data or {}).get("text"))
    c.expect(got.ok and got.data.get("revision") == head, "revision %s, HEAD %s" % ((got.data or {}).get("revision"), head))
    bad = ctx.m.call("read_file", {"repo": name, "path": "../etc/passwd"})
    c.expect(not bad.ok, "traversal accepted: %s" % show(bad))


@case("AT04", "search_text regex and pathPrefix; the enclosing symbol is the section for code (S5.34 UC-G34.4)", "M",
      "regex 'delete\\w+' in src/ finds Svc.java:4 with section purge")
def at04(ctx, c):
    name, r = _files_repo(ctx, "at04")
    got = ctx.m.call("search_text", {"repo": name, "query": "delete\\w+", "regex": True, "pathPrefix": "src/"})
    hits = got.data.get("hits", []) if got.ok else []
    c.expect(len(hits) == 1 and hits[0]["line"] == 4 and hits[0]["section"] == "purge", show(got))


def _sql(query):
    """One-value query against the e2e Postgres (container from e2e/run.sh)."""
    out = subprocess.check_output(["docker", "exec", os.environ.get("DEVACT_PG", "dylext-devact-pg"), "psql", "-U",
                                   "dylext", "-d", "dylext", "-Atc", query]).decode().strip()
    return out


@case("SN01", "restart while a snapshot capture is queued leaves no BUILDING snapshot behind (S5.35 UC-G35.5)", "M",
      "kill the server right after a commit sync with async capture; a new server finishes or fails it, none stays BUILDING")
def sn01(ctx, c):
    m = ctx.server(extra=["--dylext.snapshots.async=true"])
    name, r = _callers_repo(ctx, "sn01", 3, server=m)
    for i in range(200):
        r.write("Gen%d.java" % i, "package p;\npublic class Gen%d { void g(){ new Target().hot(); } }\n" % i)
    r.commit("many")
    m.call("sync", {"repo": name, "root": r.path})
    m.p.kill()
    m2 = ctx.server(extra=["--dylext.snapshots.async=true", "--dylext.snapshots.abandoned-after=PT5S",
                           "--dylext.snapshots.janitor-ms=2000", "--dylext.snapshots.janitor-initial-ms=1000"])
    m2.call("outline", {"repo": name, "path": "Target.java"})
    building = None
    for _ in range(60):
        building = _sql("SELECT count(*) FROM snapshots WHERE repo = '%s' AND status = 'BUILDING' "
                        "AND updated_at < now() - interval '2 seconds'" % name)
        if building == "0":
            break
        time.sleep(1)
    c.expect(building == "0", "abandoned BUILDING snapshots after restart: %s" % building)


@case("SN02", "a DB outage during a capture marks it FAILED and the next sync captures again (S5.35 UC-G35.5)", "M",
      "pause Postgres during an async capture; after it returns, the repo gets a READY snapshot of HEAD")
def sn02(ctx, c):
    m = ctx.server(extra=["--dylext.snapshots.async=true"])
    name, r = _callers_repo(ctx, "sn02", 3, server=m)
    for i in range(200):
        r.write("Gen%d.java" % i, "package p;\npublic class Gen%d { void g(){ new Target().hot(); } }\n" % i)
    r.commit("many")
    m.call("sync", {"repo": name, "root": r.path})
    pg = os.environ.get("DEVACT_PG", "dylext-devact-pg")
    subprocess.check_call(["docker", "pause", pg], stdout=subprocess.DEVNULL)
    time.sleep(3)
    subprocess.check_call(["docker", "unpause", pg], stdout=subprocess.DEVNULL)
    head = subprocess.check_output(["git", "-C", r.path, "rev-parse", "HEAD"]).decode().strip()
    ready = None
    for _ in range(60):
        m.call("sync", {"repo": name, "root": r.path})
        ready = _sql("SELECT count(*) FROM snapshots WHERE repo = '%s' AND base_revision = '%s' AND status = 'READY'"
                     % (name, head))
        if ready == "1":
            break
        time.sleep(1)
    c.expect(ready == "1", "no READY snapshot of HEAD after the outage: %s" % ready)


@case("SN03", "pruning while a reader uses a snapshot: the reader's answer completes (S5.35 UC-G35.5)", "M",
      "keep=1 and repeated commits while analyze_impact runs in a loop: every call answers ok")
def sn03(ctx, c):
    m = ctx.server(extra=["--dylext.snapshots.keep=1", "--dylext.snapshots.async=false"])
    name, r = _callers_repo(ctx, "sn03", 3, server=m)
    reader = ctx.server(extra=["--dylext.snapshots.keep=1"])
    errors = []
    stop = []

    def loop():
        while not stop:
            got = reader.call("analyze_impact", {"symbolId": "%s:Target.java:p.Target#hot()" % name})
            if not got.ok:
                errors.append(got.msg)

    t = threading.Thread(target=loop)
    t.start()
    for i in range(8):
        r.write("Extra%d.java" % i, "package p;\npublic class Extra%d { void e(){ new Target().hot(); } }\n" % i)
        r.commit("c%d" % i)
        m.call("sync", {"repo": name, "root": r.path})
    stop.append(True)
    t.join()
    c.expect(not errors, "reader failed while snapshots were pruned: %s" % errors[:3])


@case("SN04", "two instances with async capture on one DB: one READY snapshot per identity (S5.35 UC-G35.5)", "M",
      "both sync the same commit concurrently; snapshots has exactly one row for (repo, HEAD)")
def sn04(ctx, c):
    a = ctx.server(extra=["--dylext.snapshots.async=true"])
    name, r = _callers_repo(ctx, "sn04", 3, server=a)
    b = ctx.server(extra=["--dylext.snapshots.async=true"])
    r.write("New.java", "package p;\npublic class New { void n(){ new Target().hot(); } }\n")
    r.commit("new")
    ts = [threading.Thread(target=lambda s=s: s.call("sync", {"repo": name, "root": r.path})) for s in (a, b)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    head = subprocess.check_output(["git", "-C", r.path, "rev-parse", "HEAD"]).decode().strip()
    rows = None
    for _ in range(30):
        rows = _sql("SELECT count(*) || '/' || count(*) FILTER (WHERE status = 'READY') FROM snapshots "
                    "WHERE repo = '%s' AND base_revision = '%s'" % (name, head))
        if rows == "1/1":
            break
        time.sleep(1)
    c.expect(rows == "1/1", "snapshots for (repo, HEAD) as rows/ready: %s" % rows)


@case("GF02", "an unrelated test edit does not silence untested_change (S5.3)", "H",
      "hot() body edit + an edit to a test that never calls hot -> untested_change reports hot()")
def gf02(ctx, c):
    name, r = _callers_repo(ctx, "gf02", 1)
    r.write("src/test/java/p/OtherTest.java", "package p;\npublic class OtherTest { void t(){ int x = 1; } }\n")
    r.commit("other test")
    ctx.m.call("sync", {"repo": name, "root": r.path})
    r.write("Target.java", "package p;\npublic class Target {\n  public void hot(){\n    int y = 2;\n  }\n}\n")
    r.write("src/test/java/p/OtherTest.java", "package p;\npublic class OtherTest { void t(){ int x = 2; } }\n")
    got = ctx.m.call("review_change", {"repo": name})
    fs = [f for f in got.data.get("payload", got.data).get("findings", [])] if got.ok else []
    hits = [f for f in fs if f.get("ruleId") == "dylext.untested_change" and "hot" in (f.get("symbolId") or "")]
    c.expect(got.ok and hits, "untested hot() not reported: %s" % show(got))


@case("GF03", "explain_symbol and prepare show interface users like analyze_impact (S5.4)", "H",
      "an implementation's field/ctor users of its interface are via_interface rows in all three workflow tools")
def gf03(ctx, c):
    name = ctx.rname("gf03")
    r = Repo.create(name)
    r.write("p/Store.java", "package p;\npublic interface Store { void put(String k); }\n")
    r.write("p/PgStore.java", "package p;\npublic class PgStore implements Store { public void put(String k){} }\n")
    r.write("p/Caller.java", "package p;\npublic class Caller { private final Store store;\n"
            "  public Caller(Store s){ this.store = s; }\n  public void run(){ store.put(\"a\"); } }\n")
    r.commit("init")
    ctx.m.call("index", {"repo": name, "root": r.path})
    cats = {}
    for tool, args in (("analyze_impact", {"repo": name, "symbol": "PgStore"}),
                       ("explain_symbol", {"repo": name, "symbol": "PgStore"}),
                       ("prepare_implementation_context", {"repo": name, "query": "PgStore", "topK": 1})):
        got = ctx.m.call(tool, args)
        rows = got.data.get("payload", {}).get("evidence", []) if got.ok else []
        cats[tool] = sorted({x.get("cat") for x in rows if isinstance(x, dict)})
    c.expect(all("via_interface" in v for v in cats.values()), "via_interface missing: %s" % cats)


@case("GF04", "PR review with a never-synced base finds an un-updated caller by name (S5.9)", "H",
      "base commit never indexed; head renames hot() and Caller1 still calls it -> callers_not_updated (name-based)")
def gf04(ctx, c):
    name = ctx.rname("gf04")
    r = Repo.create(name)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){} }\n")
    r.write("Caller1.java", "package p;\npublic class Caller1 { public void c(){ new Target().hot(); } }\n")
    r.commit("base, never indexed")
    base = r.git("rev-parse", "HEAD").strip()
    r.write("Target.java", "package p;\npublic class Target { public void warm(){} }\n")
    r.commit("rename hot")
    ctx.m.call("index", {"repo": name, "root": r.path})
    got = ctx.m.call("review_pull_request", {"repo": name, "baseRef": base})
    p = got.data.get("payload", got.data) if got.ok else {}
    fs = [f for f in p.get("findings", []) if f.get("ruleId") == "dylext.callers_not_updated"]
    c.expect(got.ok and fs and "name-based" in fs[0].get("message", ""), "no name-based finding: %s" % show(got))


@case("CS01", "change_set maps a dirty edit and a commit to the touched symbols (S4.1)", "H",
      "a body edit is body_changed on the method only; the commit view lists the added caller")
def cs01(ctx, c):
    name, r = _callers_repo(ctx, "cs01", 1)
    r.write("Target.java", "package p;\npublic class Target {\n  public void hot(){\n    int x = 1;\n  }\n}\n")
    got = ctx.m.call("change_set", {"repo": name})
    syms = [s for f in got.data.get("changedFiles", []) for s in f.get("symbols", [])] if got.ok else []
    c.expect(got.ok and got.data.get("isDirty") is True, "working tree not dirty: %s" % show(got))
    pairs = sorted((s["name"], s["symbolChange"]) for s in syms)
    c.expect(pairs == [("Target", "body_changed"), ("hot", "body_changed")], "unexpected mapping: %s" % syms)
    r.write("Caller2.java", "package p;\npublic class Caller2 { public void c(){ new Target().hot(); } }\n")
    r.commit("add caller")
    got = ctx.m.call("change_set", {"repo": name, "mode": "commit"})
    ids = got.data.get("affectedSymbolIds", []) if got.ok else []
    c.expect(any("Caller2.java" in i for i in ids), "commit view misses Caller2: %s" % ids)
    bad = ctx.m.call("change_set", {"repo": name, "mode": "commit", "commit": "deadbeef"})
    c.expect(not bad.ok and bad.code == -32602, "bad commit not rejected as invalid params: %s" % show(bad))


@case("RV01", "review_change flags an un-updated caller of a signature change and validates findings (S4.2)", "H",
      "callers_not_updated is verified_on_diff with the caller as evidence; an off-diff finding is rejected")
def rv01(ctx, c):
    name, r = _callers_repo(ctx, "rv01", 1)
    r.write("Target.java", "package p;\npublic class Target { public void hot(int x){} }\n")
    got = ctx.m.call("review_change", {"repo": name, "findings": [
        {"ruleId": "lint.on", "path": "Target.java", "startLine": 2},
        {"ruleId": "lint.off", "path": "Caller1.java", "startLine": 1}]})
    c.expect(got.ok, "call failed: %s" % show(got))
    p = got.data.get("payload", {}) if got.ok else {}
    found = {f["ruleId"]: f for f in p.get("findings", [])}
    f = found.get("dylext.callers_not_updated")
    c.expect(f is not None and f.get("validationStatus") == "verified_on_diff", "no verified callers finding: %s" % p)
    if f:
        ev = ctx.m.call("get_evidence", {"analysisId": got.data.get("analysisId"), "evidenceIds": f["evidenceIds"]})
        rows = ev.data.get("payload", {}).get("evidence", []) if ev.ok else []
        c.expect(any(e.get("category") == "caller" and "Caller1" in e.get("subjectUri", "") for e in rows),
                 "caller evidence missing: %s" % show(ev))
    c.expect("lint.on" in found, "on-diff submitted finding not verified: %s" % p.get("findings"))
    c.expect([x["ruleId"] for x in p.get("rejected", [])] == ["lint.off"], "rejections: %s" % p.get("rejected"))


@case("RV02", "review_change applies scoped Markdown rules: forbid checks, prose hand-off, audit (S4.3)", "H",
      "a forbid rule finds the added line; the prose rule is handed off until checkedRules names it")
def rv02(ctx, c):
    name, r = _callers_repo(ctx, "rv02", 1)
    r.write("REVIEW.md", "- [NO-PRINT] no prints. forbid: `System\\.out` severity: high\n- [DOC-2] document it\n")
    r.write("ui/REVIEW.md", "- UI-1: escape\n")
    r.commit("rules")
    ctx.m.call("sync", {"repo": name, "root": r.path})
    r.write("Target.java", "package p;\npublic class Target { public void hot(){\n System.out.println(1);\n} }\n")
    got = ctx.m.call("review_change", {"repo": name})
    p = got.data.get("payload", {}) if got.ok else {}
    cov = {x["ruleId"]: x for x in p.get("ruleCoverage", [])}
    hits = [f for f in p.get("findings", []) if f["ruleId"] == "NO-PRINT"]
    c.expect(len(hits) == 1 and hits[0]["startLine"] == 3, "forbid finding: %s" % p.get("findings"))
    c.expect([x["ruleId"] for x in p.get("rules", [])] == ["DOC-2"], "hand-off: %s" % p.get("rules"))
    c.expect(cov.get("DOC-2", {}).get("reason") == "agent_evaluation_required", "DOC-2 coverage: %s" % cov.get("DOC-2"))
    c.expect(cov.get("UI-1", {}).get("status") == "not_applicable", "UI-1 coverage: %s" % cov.get("UI-1"))
    again = ctx.m.call("review_change", {"repo": name, "checkedRules": ["DOC-2"]})
    cov2 = {x["ruleId"]: x for x in again.data.get("payload", {}).get("ruleCoverage", [])} if again.ok else {}
    c.expect(cov2.get("DOC-2", {}).get("status") == "applied", "checkedRules ignored: %s" % cov2.get("DOC-2"))


@case("RV03", "review_change ingests a SARIF log and keeps only results on the diff (S4.4)", "M",
      "the result on the changed line is a verified <tool>:<rule> finding; the other is rejected off_diff")
def rv03(ctx, c):
    name, r = _callers_repo(ctx, "rv03", 1)
    r.write("Target.java", "package p;\npublic class Target { public void hot(){ int x = 1; } }\n")

    def res(rule, line):
        return {"ruleId": rule, "level": "warning", "message": {"text": "m"}, "locations": [{"physicalLocation": {
            "artifactLocation": {"uri": "Target.java"}, "region": {"startLine": line}}}]}
    sarif = {"version": "2.1.0", "runs": [{"tool": {"driver": {"name": "Lint"}},
                                          "results": [res("on", 2), res("off", 1)]}]}
    got = ctx.m.call("review_change", {"repo": name, "sarif": sarif})
    p = got.data.get("payload", {}) if got.ok else {}
    c.expect("lint:on" in [f["ruleId"] for f in p.get("findings", [])], "sarif finding missing: %s" % show(got))
    c.expect([x["ruleId"] for x in p.get("rejected", [])] == ["lint:off"], "rejections: %s" % p.get("rejected"))
    bad = ctx.m.call("review_change", {"repo": name, "sarif": "{nope"})
    c.expect(not bad.ok and bad.code == -32602, "invalid sarif not rejected: %s" % show(bad))


@case("RV04", "review_pull_request enforces base rules and only proposes the PR's rule edits (S4.5)", "H",
      "a rule deleted by the PR still fires; the rule it adds is listed as added and not applied")
def rv04(ctx, c):
    name, r = _callers_repo(ctx, "rv04", 1)
    r.write("REVIEW.md", "- [NO-PRINT] no prints. forbid: `System\\.out`\n")
    r.commit("rules")
    r.git("branch", "-M", "main")
    r.git("checkout", "-q", "-b", "feature")
    r.write("REVIEW.md", "- [NEW-1] new. forbid: `System`\n")
    r.write("Target.java", "package p;\npublic class Target { public void hot(){\n System.out.println(1);\n} }\n")
    r.commit("feature")
    got = ctx.m.call("review_pull_request", {"repo": name, "baseRef": "main", "headRef": "feature"})
    p = got.data.get("payload", {}) if got.ok else {}
    rules = [f["ruleId"] for f in p.get("findings", [])]
    c.expect("NO-PRINT" in rules and "NEW-1" not in rules, "base policy not enforced: %s" % show(got))
    changes = sorted((x["ruleId"], x["change"]) for x in p.get("proposedPolicyChanges", []))
    c.expect(changes == [("NEW-1", "added"), ("NO-PRINT", "removed")], "proposed: %s" % changes)


@case("EV01", "a rename commit appends a repo.index.updated event with the rename to the outbox (S4.8)", "H",
      "index_events lists the repo's event with renamed [{from: ...#hot(), to: ...#warm()}]")
def ev01(ctx, c):
    name, r = _callers_repo(ctx, "ev01", 1)
    r.write("Target.java", "package p;\npublic class Target { public void warm(){} }\n")
    r.commit("rename")
    ctx.m.call("sync", {"repo": name, "root": r.path})
    renamed = []
    after = 0
    for _ in range(20):
        while True:   # F-076: in a full run the shared outbox holds more than one page of other cases' events
            got = ctx.m.call("index_events", {"after": after, "limit": 500})
            page = got.data.get("events", []) if got.ok else []
            renamed += [x for e in page if e.get("repoId") == name for x in e.get("renamed", [])]
            if not page:
                break
            after = got.data.get("next") or page[-1].get("seq", after)
        if renamed:
            break
        time.sleep(0.5)   # snapshot publish (and so the event) may be asynchronous
    c.expect(any(x["from"].endswith("#hot()") and x["to"].endswith("#warm()") for x in renamed),
             "no rename event: %s" % renamed)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default="", help="comma list of case ids or group letters, e.g. O,B05")
    ap.add_argument("--report", default="", help="write a markdown report to this path")
    ap.add_argument("--strict", action="store_true", help="exit 1 if any case is a GAP or ERROR (CI gate)")
    a = ap.parse_args()
    if not os.path.exists(JAR):
        sys.exit("jar not found: %s (run: mvn -B -DskipTests package)" % JAR)
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    sel = [t.strip().upper() for t in a.only.split(",") if t.strip()]
    ctx, results = Ctx(), []
    try:
        for cs in CASES:
            if sel and not any(cs["id"].startswith(t) for t in sel):
                continue
            c, t0 = Chk(cs["desired"]), time.time()
            try:
                cs["fn"](ctx, c)
                status = "GAP" if c.fails else "PASS"
            except Skip as e:
                status = "SKIP"
                c.notes.append(str(e))
            except Exception as e:  # harness problem — never reported as a gap
                status = "ERROR"
                c.notes.append("harness error: %r" % (e,))
            dt = time.time() - t0
            results.append((cs, status, c, dt))
            print("[%-5s] %s  %s  (%.1fs)" % (status, cs["id"], cs["title"], dt))
            for want, got in c.fails:
                print("          wanted: %s\n          got   : %s" % (want, got))
            for n in c.notes:
                print("          note  : %s" % n)
    finally:
        ctx.close_all()
    counts = {}
    for _, st, _, _ in results:
        counts[st] = counts.get(st, 0) + 1
    print("\nSUMMARY: " + ", ".join("%s=%d" % (k, counts[k]) for k in ("PASS", "GAP", "ERROR", "SKIP") if k in counts))
    if a.report:
        rev = sh(["git", "-C", ROOT, "rev-parse", "--short", "HEAD"], check=False).strip()
        write_report(a.report, results, {"rev": rev, "when": time.strftime("%Y-%m-%d")})
        print("report written: %s" % a.report)
    if a.strict and (counts.get("GAP", 0) or counts.get("ERROR", 0)):
        sys.exit(1)


if __name__ == "__main__":
    main()
