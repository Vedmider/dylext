#!/usr/bin/env python3
"""Dylext Python parser sidecar.

A dumb, stdlib-only language parser: POST /parse {repo,filePath,language,source} -> neutral
symbol JSON that Dylext's HttpSkeletonExtractor maps into its Symbol model. It only parses —
no indexing, storage, or git. Replaceable by any service honouring the same contract (Lego).

Neutral symbol shape:
  {kind, name, symbolPath, signature, docFirstLine, startLine, endLine, callTargets[]}
kind uses Dylext's vocabulary: MODULE, CLASS, METHOD, FIELD.
"""
import ast
import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer
from socketserver import ThreadingMixIn


class ThreadingHTTPServer(ThreadingMixIn, HTTPServer):
    daemon_threads = True


def first_doc_line(node):
    doc = ast.get_docstring(node)
    if not doc:
        return ""
    for line in doc.splitlines():
        s = line.strip()
        if s:
            return s
    return ""


def _expr(node):
    """Render a simple expression to source — portable across Python versions (no ast.unparse)."""
    if node is None:
        return ""
    if hasattr(ast, "unparse"):
        try:
            return ast.unparse(node)
        except Exception:
            pass
    if isinstance(node, ast.Name):
        return node.id
    if isinstance(node, ast.Attribute):
        return _expr(node.value) + "." + node.attr
    if isinstance(node, ast.Constant):
        return repr(node.value)
    if isinstance(node, getattr(ast, "Str", ())):
        return repr(node.s)
    if isinstance(node, getattr(ast, "Num", ())):
        return repr(node.n)
    if isinstance(node, getattr(ast, "NameConstant", ())):
        return repr(node.value)
    if isinstance(node, ast.Subscript):
        return _expr(node.value) + "[" + _expr(_subscript_value(node.slice)) + "]"
    if isinstance(node, ast.Tuple):
        return ", ".join(_expr(e) for e in node.elts)
    return "..."


def _subscript_value(sl):
    # py3.8-: slice wrapped in ast.Index; py3.9+: bare expr
    return getattr(sl, "value", sl)


def annotation(node):
    return _expr(node)


def _literal(node):
    return _expr(node)


def _arg(p):
    return p.arg + (": " + annotation(p.annotation) if p.annotation else "")


def func_signature(node):
    a = node.args
    parts = []
    posonly = getattr(a, "posonlyargs", [])
    positional = posonly + a.args
    # defaults align to the tail of positional args
    defaults = a.defaults
    first_default = len(positional) - len(defaults)
    for i, p in enumerate(positional):
        s = _arg(p)
        if i >= first_default:
            s += " = " + _literal(defaults[i - first_default])
        parts.append(s)
    if posonly:
        parts.insert(len(posonly), "/")
    if a.vararg:
        parts.append("*" + _arg(a.vararg))
    elif a.kwonlyargs:
        parts.append("*")
    for i, p in enumerate(a.kwonlyargs):
        s = _arg(p)
        if a.kw_defaults[i] is not None:
            s += " = " + _literal(a.kw_defaults[i])
        parts.append(s)
    if a.kwarg:
        parts.append("**" + _arg(a.kwarg))
    prefix = "async def " if isinstance(node, ast.AsyncFunctionDef) else "def "
    ret = " -> " + annotation(node.returns) if node.returns else ""
    return f"{prefix}{node.name}({', '.join(parts)}){ret}"


def decorators(node):
    names = []
    for d in getattr(node, "decorator_list", []):
        t = d.func if isinstance(d, ast.Call) else d
        if isinstance(t, ast.Name):
            names.append(t.id)
        elif isinstance(t, ast.Attribute):
            names.append(t.attr)
    return names


def call_targets(node):
    """Qualified where resolvable: receiver.method / alias.func / self.attr.method; bare otherwise."""
    names = []
    for n in ast.walk(node):
        if isinstance(n, ast.Call):
            rendered = _callee(n.func)
            if rendered:
                names.append(rendered)
    seen, out = set(), []
    for n in names:
        if n not in seen:
            seen.add(n)
            out.append(n)
    return out


# typing / builtin names are never repo types (S5.28).
_BUILTIN_TYPES = {"int", "str", "float", "bool", "bytes", "bytearray", "complex", "None", "list", "dict", "set",
                  "frozenset", "tuple", "object", "type", "Any", "Optional", "Union", "List", "Dict", "Set",
                  "FrozenSet", "Tuple", "Callable", "Iterable", "Iterator", "Generator", "AsyncIterator",
                  "AsyncIterable", "Awaitable", "Coroutine", "Sequence", "Mapping", "MutableMapping",
                  "MutableSequence", "Type", "ClassVar", "Final", "Literal", "Annotated", "TypeVar", "Self",
                  "NoReturn", "Never", "Protocol", "NamedTuple", "TypedDict", "Collection", "Container"}


def _annotation_names(node, out):
    """Named types inside an annotation: Name, a.b.Name, X[Y, Z], 'Forward', X | Y."""
    if node is None:
        return
    if isinstance(node, ast.Name):
        if node.id not in _BUILTIN_TYPES:
            out.append(node.id)
    elif isinstance(node, ast.Attribute):
        if node.attr not in _BUILTIN_TYPES:
            out.append(node.attr)
    elif isinstance(node, ast.Subscript):
        _annotation_names(node.value, out)
        _annotation_names(node.slice, out)
    elif isinstance(node, ast.Tuple):
        for e in node.elts:
            _annotation_names(e, out)
    elif isinstance(node, ast.BinOp):
        _annotation_names(node.left, out)
        _annotation_names(node.right, out)
    elif isinstance(node, ast.Constant) and isinstance(node.value, str):
        try:
            _annotation_names(ast.parse(node.value, mode="eval").body, out)
        except SyntaxError:
            pass


def type_refs(node):
    """^*.Name for parameter, return and local annotations of a function, or a field's annotation."""
    names = []
    if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
        a = node.args
        for arg in a.posonlyargs + a.args + a.kwonlyargs + [a.vararg, a.kwarg]:
            if arg is not None:
                _annotation_names(arg.annotation, names)
        _annotation_names(node.returns, names)
        for n in ast.walk(node):
            if isinstance(n, ast.AnnAssign) and n is not node:
                _annotation_names(n.annotation, names)
    elif isinstance(node, ast.AnnAssign):
        _annotation_names(node.annotation, names)
    seen, out = set(), []
    for n in names:
        if n not in seen:
            seen.add(n)
            out.append("^*." + n)
    return out


def _callee(f):
    """Render a call target: Name -> id; Attribute chain -> a.b.c; else bare attr/''"""
    if isinstance(f, ast.Name):
        return f.id
    if isinstance(f, ast.Attribute):
        base = _callee(f.value)
        return (base + "." + f.attr) if base else f.attr
    return ""


def module_imports(tree):
    out = []
    for n in tree.body:
        if isinstance(n, ast.Import):
            for a in n.names:
                out.append(a.name + (" as " + a.asname if a.asname else ""))
        elif isinstance(n, ast.ImportFrom):
            mod = n.module or ""
            for a in n.names:
                out.append(mod + "." + a.name + (" as " + a.asname if a.asname else ""))
    return out


def end_line(node):
    return getattr(node, "end_lineno", None) or node.lineno


def _field_from_assign(child, prefix, receiver):
    """A module-level or class-body assignment -> FIELD. Returns one symbol or None."""
    target = None
    ret = ""
    value = None
    if isinstance(child, ast.AnnAssign) and isinstance(child.target, ast.Name):
        target = child.target.id
        ret = annotation(child.annotation)
        value = child.value
    elif isinstance(child, ast.Assign) and len(child.targets) == 1 \
            and isinstance(child.targets[0], ast.Name):
        target = child.targets[0].id
        value = child.value
    if target is None:
        return None
    sig = target
    if ret:
        sig += ": " + ret
    if value is not None:
        sig += " = " + _literal(value)
    path = (prefix + "." + target) if prefix else target
    sym = {"kind": "FIELD", "name": target, "symbolPath": path, "signature": sig,
           "startLine": child.lineno, "endLine": end_line(child), "callTargets": type_refs(child)}
    if receiver:
        sym["receiver"] = receiver
    if ret:
        sym["returnType"] = ret
    return sym


def extract(source):
    try:
        tree = ast.parse(source)
    except SyntaxError:
        return None  # signal: let Dylext synthesize the MODULE fallback
    symbols = []

    def visit(node, prefix, receiver):
        for child in node.body if hasattr(node, "body") else []:
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)):
                path = f"{prefix}#{child.name}" if prefix else child.name
                mods = decorators(child)
                if isinstance(child, ast.AsyncFunctionDef):
                    mods.append("async")
                # __init__ inside a class is the constructor; @property accessors stay METHOD.
                kind = "CONSTRUCTOR" if (receiver and child.name == "__init__") else "METHOD"
                sym = {
                    "kind": kind, "name": child.name, "symbolPath": path,
                    "signature": func_signature(child),
                    "docFirstLine": first_doc_line(child),
                    "startLine": child.lineno, "endLine": end_line(child),
                    "callTargets": call_targets(child) + type_refs(child) + method_relationships(child),
                    "fqName": path.replace("#", "."),
                }
                if receiver:
                    sym["receiver"] = receiver
                if child.returns is not None:
                    sym["returnType"] = annotation(child.returns)
                if mods:
                    sym["modifiers"] = mods
                symbols.append(sym)
            elif isinstance(child, ast.ClassDef):
                path = f"{prefix}.{child.name}" if prefix else child.name
                symbols.append({
                    "kind": "CLASS", "name": child.name, "symbolPath": path,
                    "signature": f"class {child.name}",
                    "docFirstLine": first_doc_line(child),
                    "startLine": child.lineno, "endLine": end_line(child),
                    "callTargets": supertype_targets(child), "fqName": path,
                })
                visit(child, path, child.name)
            elif isinstance(child, (ast.Assign, ast.AnnAssign)):
                f = _field_from_assign(child, prefix, receiver)
                if f is not None:
                    symbols.append(f)

    visit(tree, "", "")
    return symbols


def module_exports(source):
    """Names listed in module-level __all__, if any (the public API surface)."""
    try:
        tree = ast.parse(source)
    except SyntaxError:
        return []
    for n in tree.body:
        targets = []
        if isinstance(n, ast.Assign):
            targets = n.targets
        elif isinstance(n, ast.AnnAssign):
            targets = [n.target]
        if any(isinstance(t, ast.Name) and t.id == "__all__" for t in targets):
            val = n.value
            if isinstance(val, (ast.List, ast.Tuple)):
                return [_expr(e).strip("'\"") for e in val.elts]
    return []


def extract_imports(source):
    try:
        return module_imports(ast.parse(source))
    except SyntaxError:
        return []


_VERBS = ("get", "post", "put", "delete", "patch", "head", "options")


def _route_path(call):
    if call.args and isinstance(call.args[0], ast.Constant) and isinstance(call.args[0].value, str):
        return call.args[0].value
    for kw in call.keywords:
        if kw.arg in ("path", "rule") and isinstance(kw.value, ast.Constant):
            return str(kw.value.value)
    return None


def method_relationships(node):
    """S5.28 part 3: @overrides from @override, @endpoint from Flask/FastAPI route decorators."""
    out = []
    for d in getattr(node, "decorator_list", []):
        t = d.func if isinstance(d, ast.Call) else d
        name = t.id if isinstance(t, ast.Name) else (t.attr if isinstance(t, ast.Attribute) else "")
        if name == "override" and not isinstance(d, ast.Call):
            out.append("@overrides:" + node.name)
        if not isinstance(d, ast.Call) or not isinstance(t, ast.Attribute):
            continue
        path = _route_path(d)
        if path is None:
            continue
        if name == "route":
            verbs = ["GET"]
            for kw in d.keywords:
                if kw.arg == "methods" and isinstance(kw.value, (ast.List, ast.Tuple)):
                    verbs = [str(e.value).upper() for e in kw.value.elts if isinstance(e, ast.Constant)] or verbs
            out.extend("@endpoint:%s %s" % (v, path) for v in verbs)
        elif name in _VERBS:
            out.append("@endpoint:%s %s" % (name.upper(), path))
    return out


def supertype_targets(cls):
    """Class bases as <:*.Name supertype targets (S2.13), so @overrides can bind."""
    out = []
    for b in cls.bases:
        n = b.id if isinstance(b, ast.Name) else (b.attr if isinstance(b, ast.Attribute) else None)
        if n and n not in ("object", "ABC", "Protocol", "Generic", "Exception", "Enum"):
            out.append("<:*." + n)
    return out


def _is_test_file(file_path):
    parts = (file_path or "").replace("\\", "/").split("/")
    base = parts[-1]
    return base.startswith("test_") or base.endswith("_test.py") or any(p in ("test", "tests") for p in parts[:-1])


def import_targets(tree):
    out = []
    for n in tree.body:
        if isinstance(n, ast.ImportFrom) and n.module:
            out.extend("@import:%s.%s" % (n.module, a.name) for a in n.names if a.name != "*")
        elif isinstance(n, ast.Import):
            out.extend("@import:" + a.name for a in n.names if "." in a.name)
    return out


def add_relationships(module, members, source, file_path):
    try:
        module["callTargets"] = import_targets(ast.parse(source))
    except SyntaxError:
        pass
    if not _is_test_file(file_path):
        return
    for m in members:
        name = m.get("name", "")
        if m.get("kind") == "METHOD" and name.startswith("test_") and len(name) > 5:
            m["callTargets"] = m.get("callTargets", []) + ["@tests:*." + name[5:]]
        elif m.get("kind") == "CLASS" and name.startswith("Test") and len(name) > 4 and name[4].isupper():
            m["callTargets"] = m.get("callTargets", []) + ["@tests:*." + name[4:]]


def build_symbols(source, file_path):
    """Full wire response: a MODULE symbol (carrying imports) + member symbols."""
    members = extract(source)
    if members is None:
        return []
    name = file_path.rsplit("/", 1)[-1] if file_path else "<module>"
    module = {"kind": "MODULE", "name": name, "symbolPath": "<module>",
              "signature": name, "docFirstLine": "", "startLine": 1,
              "endLine": max((m.get("endLine", 1) for m in members), default=1),
              "callTargets": [], "imports": extract_imports(source)}
    add_relationships(module, members, source, file_path)
    exports = module_exports(source)
    if exports:
        module["modifiers"] = ["__all__:" + ",".join(exports)]
    return [module] + members


def parse_result(source, file_path):
    """Returns (symbols, parse_ok, error). Distinguishes a syntax failure (parse_ok=False)
    from a genuinely empty-but-valid file (parse_ok=True, symbols=[module])."""
    try:
        ast.parse(source)
    except SyntaxError as e:
        return [], False, "SyntaxError: %s (line %s)" % (e.msg, e.lineno)
    return build_symbols(source, file_path), True, None


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # quiet

    def do_GET(self):
        if self.path == "/health":
            self._send(200, {"status": "UP", "tier": "T2"})
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/parse":
            self._send(404, {"error": "not found"})
            return
        try:
            length = int(self.headers.get("content-length", 0))
            req = json.loads(self.rfile.read(length) or b"{}")
            symbols, parse_ok, error = parse_result(
                req.get("source", ""), req.get("filePath", ""))
            body = {"symbols": symbols, "parseOk": parse_ok}
            if error:
                body["error"] = error
            self._send(200, body)
        except Exception as e:  # never 500 the indexer; degrade to empty
            self._send(200, {"symbols": [], "parseOk": False, "error": str(e)})

    def _send(self, status, body):
        payload = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def main():
    port = int(os.environ.get("PORT", "9091"))
    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    print(f"python parser sidecar on :{port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
