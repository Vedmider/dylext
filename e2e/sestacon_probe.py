#!/usr/bin/env python3
"""Black-box probe of Sestacon's HTTP API (default http://localhost:18080). Python 3.6 compatible.

Each case states the DESIRED behaviour; a miss is a GAP. Run: python3 e2e/sestacon_probe.py [--only SA02,SA06]
"""
import argparse
import json
import sys
import time
import uuid
import urllib.error
import urllib.request

BASE = "http://localhost:18080"
CASES = []


RATE_LIMIT_RETRIES = 2   # UC-G19.9: a 429 after a bulk ingest is the limiter, not a GAP: wait it out


def http(method, path, body=None, headers=None, timeout=30):
    for attempt in range(RATE_LIMIT_RETRIES + 1):
        status, text, retry_after = _http_once(method, path, body, headers, timeout)
        if status != 429 or attempt == RATE_LIMIT_RETRIES:
            return status, text
        wait = int(retry_after) if (retry_after or "").isdigit() else 65
        print("  (429 from %s %s: waiting %ds for the rate-limit window)" % (method, path, wait), flush=True)
        time.sleep(wait)
    return status, text


def _http_once(method, path, body, headers, timeout):
    req = urllib.request.Request(BASE + path, data=body, method=method)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read().decode("utf-8", "replace"), None
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace"), e.headers.get("Retry-After")
    except Exception as e:  # noqa: BLE001
        return -1, "%s: %s" % (type(e).__name__, e), None


def ingest(name, content, ctype="text/markdown", acl=None, source=None, extra=None):
    b = uuid.uuid4().hex
    parts = []
    fields = [("aclTags", t) for t in (acl or [])] + ([("sourceSystem", source)] if source else [])
    fields += list(extra or [])
    for k, v in fields:
        parts.append(('--%s\r\nContent-Disposition: form-data; name="%s"\r\n\r\n%s\r\n' % (b, k, v)).encode())
    data = content if isinstance(content, bytes) else content.encode("utf-8")
    parts.append(('--%s\r\nContent-Disposition: form-data; name="files"; filename="%s"\r\n'
                  "Content-Type: %s\r\n\r\n" % (b, name, ctype)).encode() + data + b"\r\n")
    parts.append(("--%s--\r\n" % b).encode())
    return http("POST", "/api/ingest", b"".join(parts),
                {"Content-Type": "multipart/form-data; boundary=" + b})


def retrieve(query, roles=None, top_k=5, metadata=None):
    h = {"Content-Type": "application/json"}
    if roles:
        h["X-Roles"] = roles
    payload = {"query": query, "topK": top_k}
    if metadata:
        payload["metadata"] = metadata
    code, body = http("POST", "/api/retrieve", json.dumps(payload).encode(), h)
    try:
        return code, json.loads(body)
    except ValueError:
        return code, body


def case(cid, sev, title):
    def deco(fn):
        CASES.append((cid, sev, title, fn))
        return fn
    return deco


def uniq(prefix):
    return "%s%s" % (prefix, uuid.uuid4().hex[:8])


def has(hits, word):
    return isinstance(hits, list) and any(word in json.dumps(h, ensure_ascii=False) for h in hits)


@case("SA01", "H", "service is healthy")
def sa01():
    code, body = http("GET", "/actuator/health")
    return code == 200, "health=%s %s" % (code, body[:80])


@case("SA02", "H", "ingested doc is retrievable with its source")
def sa02():
    word = uniq("zephyrquartz")
    c, _ = ingest("probe-%s.md" % word, "# Notes\nThe %s protocol rotates keys nightly.\n" % word)
    code, hits = retrieve("%s protocol keys" % word)
    return c == 200 and code == 200 and has(hits, word), "ingest=%s retrieve=%s" % (c, code)


@case("SA03", "M", "query matching nothing returns a list, not an error")
def sa03():
    code, hits = retrieve(uniq("qqzzxx"))
    return code == 200 and isinstance(hits, list), "code=%s type=%s" % (code, type(hits).__name__)


@case("SA04", "M", "empty file is rejected with 4xx")
def sa04():
    code, body = ingest("empty.md", "")
    return 400 <= code < 500, "code=%s %s" % (code, body[:80])


@case("SA05", "M", "unsupported content type is rejected with 415")
def sa05():
    code, body = ingest("x.exe", b"MZ\x90\x00", "application/x-msdownload")
    return code == 415, "code=%s %s" % (code, body[:80])


@case("SA06", "H", "ACL-tagged doc is hidden without the role and visible with it")
def sa06():
    word = uniq("acltoken")
    ingest("acl-%s.md" % word, "Restricted: the %s vault code is rotated weekly.\n" % word, acl=["probe-role"])
    _, anon = retrieve("%s vault" % word)
    _, withrole = retrieve("%s vault" % word, roles="probe-role")
    leaked, seen = has(anon, word), has(withrole, word)
    return (not leaked) and seen, "leakedToAnon=%s visibleToRole=%s" % (leaked, seen)


@case("SA07", "M", "blank query is a 4xx, not a 5xx")
def sa07():
    code, body = http("POST", "/api/retrieve", json.dumps({"query": "  "}).encode(),
                      {"Content-Type": "application/json"})
    return 400 <= code < 500, "code=%s %s" % (code, str(body)[:80])


@case("SA08", "M", "re-ingesting the same file does not duplicate hits")
def sa08():
    word = uniq("dupcheck")
    name, text = "dup-%s.md" % word, "The %s subsystem handles retries.\n" % word
    ingest(name, text)
    ingest(name, text)
    _, hits = retrieve("%s subsystem retries" % word, top_k=10)
    n = sum(1 for h in hits if word in json.dumps(h)) if isinstance(hits, list) else -1
    return n == 1, "matching hits=%s (want 1)" % n


@case("SA09", "L", "sourceSystem metadata filter narrows results")
def sa09():
    word = uniq("srcfilter")
    ingest("a-%s.md" % word, "Shared topic %s from jira.\n" % word, source="jira")
    ingest("b-%s.md" % word, "Shared topic %s from wiki.\n" % word, source="wiki")
    _, hits = retrieve("shared topic %s" % word, top_k=10, metadata={"sourceSystem": "jira"})
    ok = isinstance(hits, list) and bool(hits) and all("wiki" not in json.dumps(h) for h in hits)
    return ok, "hits=%s" % (len(hits) if isinstance(hits, list) else hits)


@case("SA10", "M", "topK is honoured and bad topK is a 4xx or clamped, never 5xx")
def sa10():
    code1, hits = retrieve("notes", top_k=1)
    code0, _ = retrieve("notes", top_k=0)
    codeneg, _ = retrieve("notes", top_k=-5)
    ok = code1 == 200 and isinstance(hits, list) and len(hits) <= 1 and code0 < 500 and codeneg < 500
    return ok, "k=1->%s k=0->%s k=-5->%s" % (code1, code0, codeneg)


@case("SA11", "M", "unicode content is retrievable")
def sa11():
    word = uniq("unicodeword")
    ingest("uni-%s.md" % word, "Документация: сервис %s обрабатывает платежи 日本語。\n" % word)
    _, hits = retrieve("сервис %s платежи" % word)
    return has(hits, word), "hits=%s" % (len(hits) if isinstance(hits, list) else hits)


@case("SA12", "M", "chat without an LLM key fails fast with a clear message")
def sa12():
    t = time.time()
    code, body = http("POST", "/api/chat", json.dumps({"question": "what is in my notes?"}).encode(),
                      {"Content-Type": "application/json"}, timeout=25)
    took = time.time() - t
    return code != -1 and took < 20 and code < 600, "code=%s took=%.1fs %s" % (code, took, str(body)[:80])


@case("SA13", "L", "delete removes a document from retrieval")
def sa13():
    word = uniq("deltoken")
    name = "del-%s.md" % word
    ingest(name, "Temporary note about %s.\n" % word)
    code, _ = http("DELETE", "/api/documents/%s" % name)
    _, hits = retrieve("temporary note %s" % word)
    gone = isinstance(hits, list) and not has(hits, word)
    return code in (200, 204) and gone, "delete=%s gone=%s" % (code, gone)


PNG_1x1 = __import__("base64").b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==")


def ingest_json(name, content, ctype):
    code, body = ingest(name, content, ctype=ctype)
    try:
        return code, json.loads(body)
    except ValueError:
        return code, body


def change_status(resp):
    try:
        return resp["results"][0]["change"]["status"]
    except (KeyError, IndexError, TypeError):
        return None


@case("SA14", "M", "a widened format (HTML) is accepted and retrievable")
def sa14():
    word = uniq("htmlword")
    c, _ = ingest("page-%s.html" % word, "<html><body><h1>%s</h1><p>pipelines run nightly</p></body></html>" % word,
                  ctype="text/html")
    code, hits = retrieve("%s pipelines nightly" % word)
    return c == 200 and code == 200 and has(hits, word), "ingest=%s retrieve=%s" % (c, code)


@case("SA15", "M", "image ingestion is disabled (415) — OCR code retained, not allow-listed")
def sa15():
    word = uniq("imgword")
    c, body = ingest_json("diagram-%s.png" % word, PNG_1x1, "image/png")
    return c == 415, "code=%s %s" % (c, str(body)[:80])


@case("SA16", "H", "ingest reports version change: NEW then UNCHANGED on identical re-ingest")
def sa16():
    word = uniq("verword")
    name, text = "ver-%s.md" % word, "# Spec\nThe %s module caps retries at three.\n" % word
    c1, r1 = ingest_json(name, text, "text/markdown")
    c2, r2 = ingest_json(name, text, "text/markdown")
    s1, s2 = change_status(r1), change_status(r2)
    return c1 == 200 and c2 == 200 and s1 == "NEW" and s2 == "UNCHANGED", "first=%s second=%s" % (s1, s2)


@case("SA17", "H", "changed content reports a non-UNCHANGED change and a new version hash")
def sa17():
    word = uniq("chgword")
    name = "chg-%s.md" % word
    ingest_json(name, "The %s limit is 100.\n" % word, "text/markdown")
    vcode1, v1 = http("GET", "/api/documents/%s/version" % name)
    _, r2 = ingest_json(name, "The %s limit is now 250 after tuning.\n" % word, "text/markdown")
    vcode2, v2 = http("GET", "/api/documents/%s/version" % name)
    st = change_status(r2)
    try:
        h1 = json.loads(v1)["docHash"]
        h2 = json.loads(v2)["docHash"]
    except (ValueError, KeyError):
        h1 = h2 = None
    ok = vcode1 == 200 and vcode2 == 200 and st in ("PARTIAL", "FULL") and h1 and h2 and h1 != h2
    return ok, "status=%s hashChanged=%s" % (st, h1 != h2)


@case("SA18", "M", "version of an unknown document is 404")
def sa18():
    code, _ = http("GET", "/api/documents/%s/version" % uniq("nosuchdoc"))
    return code == 404, "code=%s" % code


@case("SA19", "H", "chunk-ingest (/api/documents) reports a version change like the file path")
def sa19():
    word = uniq("chunkver")
    doc = "chunkdoc-%s" % word
    body = json.dumps([{"documentId": doc, "sectionPath": "s1",
                        "content": "The %s rule caps size at ten." % word}]).encode()
    h = {"Content-Type": "application/json"}
    c1, b1 = http("POST", "/api/documents", body, h)
    c2, b2 = http("POST", "/api/documents", body, h)

    def status(b):
        try:
            return json.loads(b)["changes"][0]["status"]
        except (ValueError, KeyError, IndexError):
            return None

    s1, s2 = status(b1), status(b2)
    return c1 == 200 and c2 == 200 and s1 == "NEW" and s2 == "UNCHANGED", "first=%s second=%s" % (s1, s2)


def chat(question, roles=None):
    h = {"Content-Type": "application/json"}
    if roles:
        h["X-Roles"] = roles
    code, body = http("POST", "/api/chat", json.dumps({"question": question}).encode(), h, timeout=90)
    try:
        return code, json.loads(body)
    except ValueError:
        return code, {}


@case("SA20", "H", "cached chat answer is not served to a role differing only in case (F-021)")
def sa20():
    word = uniq("vexnor")
    ingest("%s.md" % word, "The bonus pool for the %s division is 412000 euros.\n" % word, acl=["FINANCE"])
    q = "What is the bonus pool for the %s division?" % word
    chat(q, "FINANCE")
    _, other = chat(q, "finance")
    leaked = "412" in json.dumps(other) or other.get("cached")
    return not leaked, "lowercase role got cached=%s sources=%s" % (other.get("cached"), other.get("sources"))


@case("SA21", "H", "chat after deleting the source document does not serve the cached answer (F-022)")
def sa21():
    word = uniq("zorblat")
    name = "%s.md" % word
    ingest(name, "The %s activation code is 7781-QX.\n" % word)
    chat("What is the %s activation code?" % word)
    http("DELETE", "/api/documents/%s" % name)
    _, after = chat("what's the %s activation code?" % word)
    stale = name in (after.get("sources") or []) or "7781" in json.dumps(after)
    return not stale, "after delete cached=%s sources=%s" % (after.get("cached"), after.get("sources"))


@case("SA22", "H", "re-ingesting identical content with new aclTags applies the ACL (F-023)")
def sa22():
    word = uniq("klendar")
    name = "%s.md" % word
    text = "The %s merger closing date is 14 March.\n" % word
    ingest(name, text)
    ingest(name, text, acl=["LEGAL"])
    _, anon = retrieve("%s merger closing date" % word)
    _, legal = retrieve("%s merger closing date" % word, roles="LEGAL")
    return not has(anon, word) and has(legal, word), "anon=%s legal=%s" % (has(anon, word), has(legal, word))


@case("SA23", "M", "garbage/empty extraction is not stored as a retrievable chunk (PT-01)")
def sa23():
    word = uniq("garbagepdf")
    blob = bytes(bytearray((i * 37 + 11) % 256 for i in range(2048)))  # non-text bytes
    c, body = ingest_json("%s.pdf" % word, blob, "application/pdf")
    code, hits = retrieve(word)  # a query of the filename stem must NOT surface an empty-body chunk
    stored_empty = has(hits, word)
    return c == 200 and not stored_empty, "ingest=%s retrievedEmptyChunk=%s" % (c, stored_empty)


@case("SA24", "M", "/api/documents enforces a size/count limit (PT-02)")
def sa24():
    doc = uniq("bigdoc")
    chunks = [{"documentId": doc, "sectionPath": "s%d" % i, "content": "filler body %d" % i}
              for i in range(5000)]
    code, _ = http("POST", "/api/documents", json.dumps(chunks).encode(),
                   {"Content-Type": "application/json"}, timeout=120)
    return code in (400, 413), "code=%s (expected 400/413 for an over-cap batch)" % code


@case("SA25", "M", "forbidden delete does not leak a restricted doc's existence (PT-03)")
def sa25():
    word = uniq("delsecret")
    name = "%s.md" % word
    ingest(name, "The %s payroll total is 9.1 million.\n" % word, acl=["FINANCE"])
    fcode, fbody = http("DELETE", "/api/documents/%s" % name)                 # anon, restricted doc
    ucode, ubody = http("DELETE", "/api/documents/%s" % uniq("nodoc"))        # anon, unknown id

    def deleted(b):
        try:
            return json.loads(b).get("deleted")
        except (ValueError, AttributeError):
            return None
    # the oracle is any observable difference between restricted and unknown; the echoed documentId is
    # just input reflection (identical in both) and is not a leak.
    indistinguishable = fcode == 200 and fcode == ucode and deleted(fbody) == 0 == deleted(ubody)
    http("DELETE", "/api/documents/%s" % name, headers={"X-Roles": "FINANCE"})  # cleanup
    return indistinguishable, "restricted=(%s,del=%s) unknown=(%s,del=%s)" % (
        fcode, deleted(fbody), ucode, deleted(ubody))


@case("SA26", "M", "version metadata of a restricted doc is ACL-protected (PT-04)")
def sa26():
    word = uniq("vermeta")
    name = "%s.md" % word
    ingest(name, "The %s board vote tally is 7 to 2.\n" % word, acl=["BOARD"])
    acode, abody = http("GET", "/api/documents/%s/version" % name)                       # anon
    rcode, _ = http("GET", "/api/documents/%s/version" % name, headers={"X-Roles": "BOARD"})  # authorized
    leaked = acode == 200 and "docHash" in (abody or "")
    http("DELETE", "/api/documents/%s" % name, headers={"X-Roles": "BOARD"})              # cleanup
    return (not leaked) and rcode == 200, "anon=%s(leakedHash=%s) authorized=%s" % (acode, leaked, rcode)



@case("SA27", "H", "resolveContext returns symbol-linked approved docs with contract fields; drafts/ACL hidden (S4.6)")
def sa27():
    word = uniq("ctxlink")
    sym = "Zq%sService" % word.capitalize()
    ingest("%s-adr.md" % word, "# ADR\nThe %s decision.\n" % word, extra=[("symbols", "x:a/B.java:p.%s" % sym)])
    ingest("%s-draft.md" % word, "# Draft\n%s draft.\n" % word,
           extra=[("symbols", sym), ("approvalStatus", "working")])
    ingest("%s-secret.md" % word, "# Secret\n%s secret.\n" % word, acl=["BOARD"], extra=[("symbols", sym)])
    code, body = http("POST", "/api/context/resolve", json.dumps({"targetSymbols": [sym]}).encode(),
                      {"Content-Type": "application/json"})
    secs = json.loads(body).get("sections", []) if code == 200 else []
    docs = sorted(set(x["docId"] for x in secs))
    fields = all(all(k in x for k in ("docVersion", "approvalStatus", "stalenessStatus", "staleReason"))
                 for x in secs)
    bad, _ = http("POST", "/api/context/resolve", b"{}", {"Content-Type": "application/json"})
    for n in ("adr", "draft"):
        http("DELETE", "/api/documents/%s-%s.md" % (word, n))
    http("DELETE", "/api/documents/%s-secret.md" % word, headers={"X-Roles": "BOARD"})
    ok = code == 200 and docs == ["%s-adr.md" % word] and fields and bad == 400
    return ok, "code=%s docs=%s fields=%s empty=%s" % (code, docs, fields, bad)


@case("SA28", "H", "a working draft is hidden until promoted; promotion supersedes the old approved doc (S4.7)")
def sa28():
    word = uniq("lifecyc")
    old, new = "%s-old.md" % word, "%s-new.md" % word
    ingest(old, "# Old\nThe %s decision is redis.\n" % word)
    js = {"Content-Type": "application/json"}
    saved, _ = http("POST", "/api/documents/%s/working" % new, json.dumps(
        {"content": "# New\nThe %s decision is caffeine.\n" % word, "supersedes": old}).encode(), js)
    before = [h.get("source") for h in retrieve("%s decision" % word)[1] if word in h.get("source", "")]
    pcode, pbody = http("POST", "/api/documents/%s/promote" % new, b"{}", js)
    after = [h.get("source") for h in retrieve("%s decision" % word)[1] if word in h.get("source", "")]
    again, _ = http("POST", "/api/documents/%s/promote" % old, json.dumps({"to": "approved"}).encode(), js)
    for d in (old, new):
        http("DELETE", "/api/documents/%s" % d)
    sup = json.loads(pbody).get("superseded") if pcode == 200 else None
    ok = saved == 200 and before == [old] and pcode == 200 and sup == old and after == [new] and again == 409
    return ok, "save=%s before=%s promote=%s superseded=%s after=%s reapprove=%s" % (
        saved, before, pcode, sup, after, again)


@case("SA29", "H", "a rename event re-binds a doc link and marks it potentially_stale; repeats are no-ops (S4.8)")
def sa29():
    word = uniq("evrb")
    repo = "probe-%s" % word
    old, new = "%s:A.java:A#%sOld()" % (repo, word), "%s:A.java:A#%sNew()" % (repo, word)
    doc = "%s.md" % word
    ingest(doc, "# Doc\nAbout %s.\n" % word, extra=[("symbols", old)])
    js = {"Content-Type": "application/json", "X-Roles": "indexer"}

    def ev(seq, eid, snap, prev, renamed=None):
        return json.dumps({"seq": seq, "eventId": eid, "type": "repo.index.updated", "repoId": repo,
                           "snapshotId": snap, "previousSnapshotId": prev, "revision": "r" + snap,
                           "renamed": renamed or [], "source": repo}).encode()
    http("POST", "/api/events", ev(1, word + "-1", "s1", None), js)   # own source: never moves the relay cursor
    body = ev(2, word + "-2", "s2", "s1", [{"from": old, "to": new}])
    c1, b1 = http("POST", "/api/events", body, js)
    c2, b2 = http("POST", "/api/events", body, js)
    noauth, _ = http("POST", "/api/events", body, {"Content-Type": "application/json"})
    q = {"Content-Type": "application/json"}
    code, rb = http("POST", "/api/context/resolve", json.dumps({"repoId": repo, "targetSymbols": [new]}).encode(), q)
    secs = json.loads(rb).get("sections", []) if code == 200 else []
    http("DELETE", "/api/documents/%s" % doc)
    st = [(s.get("docId"), s.get("stalenessStatus")) for s in secs]
    ok = (c1 == 200 and json.loads(b1).get("status") == "processed" and json.loads(b2).get("status") == "duplicate"
          and noauth == 403 and st == [(doc, "potentially_stale")])
    return ok, "first=%s repeat=%s noauth=%s sections=%s" % (c1, (json.loads(b2) if c2 == 200 else c2), noauth, st)


@case("SA32", "H", "two event sources with overlapping seq are both applied; cursors are per source (S5.13)")
def sa32():
    word = uniq("evsrc")
    js = {"Content-Type": "application/json", "X-Roles": "indexer"}
    status, cursors = [], []
    for src in (word + "-a", word + "-b"):
        body = json.dumps({"seq": 1, "eventId": word, "type": "repo.index.updated", "repoId": "probe-" + word,
                           "snapshotId": "s1", "revision": "r1", "source": src}).encode()
        code, b = http("POST", "/api/events", body, js)
        status.append(json.loads(b).get("status") if code == 200 else code)
        code, w = http("GET", "/api/events/watermark?source=" + src)
        cursors.append(json.loads(w).get("lastSeq") if code == 200 else code)
    return status == ["processed", "processed"] and cursors == [1, 1], "status=%s cursors=%s" % (status, cursors)


@case("XS02", "H", "roles through the gateway reach Sestacon; a restricted linked doc never shows for anon (S5.17)")
def xs02():
    word = uniq("xs02")
    sym = "dylext:src/main/java/io/github/vedmider/dylext/application/FreshnessGate.java:" \
          "io.github.vedmider.dylext.application.FreshnessGate"
    doc = "%s.md" % word
    ingest(doc, "# %s\nRestricted note: ensureFresh runs before every read.\n" % word, acl=["FINANCE"],
           extra=[("symbols", sym)])
    js = {"Content-Type": "application/json"}

    def linked(tool, args):
        rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": args}}
        code, rb = http("POST", "/mcp", json.dumps(rpc).encode(), js)
        try:
            env = json.loads(rb)["result"]["content"][0]["json"]
        except (ValueError, KeyError, IndexError, TypeError):
            return "err%s" % code
        return [s.get("docId") for s in env.get("linkedKnowledge", {}).get("sections", [])]

    def resolve(roles):
        h = dict(js, **({"X-Roles": roles} if roles else {}))
        code, rb = http("POST", "/api/context/resolve", json.dumps({"repoId": "dylext", "targetSymbols": [sym]})
                        .encode(), h)
        return [s.get("docId") for s in json.loads(rb).get("sections", [])] if code == 200 else "err%s" % code

    prep = {"repo": "dylext", "query": "FreshnessGate", "topK": 3}
    expl = {"repo": "dylext", "symbol": "FreshnessGate"}
    got = {"prep_anon": linked("prepare_implementation_context", prep),
           "prep_role": linked("prepare_implementation_context", dict(prep, roles=["FINANCE"])),
           "expl_anon": linked("explain_symbol", expl),
           "res_anon": resolve(None), "res_role": resolve("FINANCE")}
    http("DELETE", "/api/documents/%s" % doc, headers={"X-Roles": "FINANCE"})
    has = {k: (isinstance(v, list) and doc in v) for k, v in got.items()}
    ok = (has == {"prep_anon": False, "prep_role": True, "expl_anon": False, "res_anon": False, "res_role": True}
          and all(isinstance(v, list) for v in got.values()))
    return ok, "contains=%s" % has


@case("XS05", "M", "prepare through the gateway carries linkedKnowledge for a linked doc (S5.16)")
def xs05():
    word = uniq("xs05")
    sym = "dylext:src/main/java/io/github/vedmider/dylext/application/FreshnessGate.java:" \
          "io.github.vedmider.dylext.application.FreshnessGate"
    doc = "%s.md" % word
    ingest(doc, "# %s\nEvery read tool calls ensureFresh first.\n" % word, extra=[("symbols", sym)])
    rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {
        "name": "prepare_implementation_context",
        "arguments": {"repo": "dylext", "query": "FreshnessGate", "topK": 3}}}
    code, rb = http("POST", "/mcp", json.dumps(rpc).encode(), {"Content-Type": "application/json"})
    http("DELETE", "/api/documents/%s" % doc)
    try:
        env = json.loads(rb)["result"]["content"][0]["json"]
    except (ValueError, KeyError, IndexError, TypeError):
        return False, "code=%s body=%s" % (code, rb[:200])
    docs = [s.get("docId") for s in env.get("linkedKnowledge", {}).get("sections", [])]
    return doc in docs, "linked=%s limitations=%s" % (docs, env.get("limitations"))


@case("SA31", "M", "resolve_context truncates an oversized best section instead of returning nothing (S5.7)")
def sa31():
    word = uniq("trunc")
    repo = "probe-%s" % word
    sym = "%s:src/A.java:p.%s" % (repo, word.capitalize())
    doc = "%s.md" % word
    text = "# Rule\n" + "".join("Line %d: %s must be keyed by epoch.\n" % (i, word) for i in range(60))
    ingest(doc, text, extra=[("symbols", sym)])
    q = {"Content-Type": "application/json"}
    code, rb = http("POST", "/api/context/resolve",
                    json.dumps({"repoId": repo, "targetSymbols": [sym], "tokenBudget": 50}).encode(), q)
    secs = json.loads(rb).get("sections", []) if code == 200 else []
    http("DELETE", "/api/documents/%s" % doc)
    ok = code == 200 and len(secs) == 1 and secs[0].get("truncated") is True and secs[0].get("text", "").endswith(".")
    return ok, "code=%s sections=%s" % (code, [(s.get("docId"), s.get("truncated"), len(s.get("text", ""))) for s in secs])


@case("SA30", "H", "a doc linked to another repo's same-named type is not returned by resolve_context (S5.2)")
def sa30():
    word = uniq("xrepo")
    mine, other = "probe-%s-fx" % word, "probe-%s-billing" % word
    t = "%sStore" % word.capitalize()
    d_other, d_mine = "%s-billing.md" % word, "%s-fx.md" % word
    ingest(d_other, "# Billing\nAbout %s.\n" % word, extra=[("symbols", "%s:src/B.java:com.billing.%s" % (other, t))])
    ingest(d_mine, "# Fx\nAbout %s.\n" % word, extra=[("symbols", "%s:src/F.java:fx.%s" % (mine, t))])
    q = {"Content-Type": "application/json"}
    body = json.dumps({"repoId": mine, "targetSymbols": ["%s:src/F.java:fx.%s" % (mine, t)]}).encode()
    code, rb = http("POST", "/api/context/resolve", body, q)
    got = sorted({s.get("docId") for s in json.loads(rb).get("sections", [])}) if code == 200 else []
    for d in (d_other, d_mine):
        http("DELETE", "/api/documents/%s" % d)
    return code == 200 and got == [d_mine], "code=%s docs=%s" % (code, got)


@case("SX10", "M", "bad /api/documents chunk payloads are RFC-7807 400s and write nothing (S5.18 UC-G18.8)")
def sx10():
    word = uniq("sx10")
    good = {"documentId": word + ".md", "sectionPath": "s1", "content": "the %s marker is valid" % word}
    bad_payloads = [("not json", b"{oops"),
                    ("object, not array", json.dumps(good).encode()),
                    ("missing content", json.dumps([{"documentId": word + "b.md", "sectionPath": "s"}]).encode()),
                    ("wrong type", json.dumps([{"documentId": 7, "sectionPath": [], "content": {}}]).encode()),
                    ("valid + empty", json.dumps([good, {"documentId": word + ".md", "sectionPath": "s2",
                                                          "content": ""}]).encode())]
    problems = []
    for label, body in bad_payloads:
        code, text = http("POST", "/api/documents", body, {"Content-Type": "application/json"})
        ok = code == 400 and ("application/problem" in text or '"status"' in text or '"title"' in text)
        if not ok:
            problems.append("%s -> %s %s" % (label, code, text[:80]))
    leaked = retrieve("%s marker" % word)
    hits = leaked[1] if isinstance(leaked, tuple) else leaked
    wrote = word in json.dumps(hits)
    http("DELETE", "/api/documents/%s.md" % word)
    return not problems and not wrote, "problems=%s partial_write=%s" % (problems, wrote)


def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default="")
    ap.add_argument("--base", default=BASE)
    ap.add_argument("--strict", action="store_true")
    a = ap.parse_args()
    BASE = a.base
    only = [x for x in a.only.split(",") if x]
    run = [c for c in CASES if not only or any(c[0].startswith(o) for o in only)]
    bad = 0
    for cid, sev, title, fn in run:
        try:
            ok, ev = fn()
            st = "PASS " if ok else "GAP  "
        except Exception as e:  # noqa: BLE001
            ok, ev, st = False, "%s: %s" % (type(e).__name__, e), "ERROR"
        bad += 0 if ok else 1
        print("[%s] %s (%s) %s\n         %s" % (st, cid, sev, title, ev))
    print("\nSUMMARY: %d case(s), %d not passing" % (len(run), bad))
    return 1 if (a.strict and bad) else 0


if __name__ == "__main__":
    sys.exit(main())
