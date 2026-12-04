'use strict';
/*
 * Dylext TypeScript/JavaScript parser sidecar. Honours parsers/CONTRACT.md:
 *   POST /parse {repo, filePath, language, source} -> {symbols:[...], parseOk:true}
 *   GET  /health -> {status:"UP"}
 * Uses the TypeScript compiler API (parses .ts/.tsx/.js/.jsx/.mjs/.cjs). Dylext owns identity,
 * hashing, storage and edges; this only reports neutral symbols. On failure returns {symbols:[]}.
 */
const http = require('http');
const ts = require('typescript');

const PORT = process.env.PORT || 9093;

function lineOf(sf, pos) {
  return sf.getLineAndCharacterOfPosition(pos).line + 1; // 1-based
}

function firstDocLine(node) {
  const full = node.getFullText();
  const ranges = ts.getLeadingCommentRanges(full, 0) || [];
  for (const r of ranges) {
    const text = full.slice(r.pos, r.end).replace(/^\/\*\*?|\*\/$/g, '').split('\n')
      .map(l => l.replace(/^\s*\*?\s?/, '').trim()).find(l => l.length > 0);
    if (text) return text;
  }
  return '';
}

function params(node) {
  if (!node.parameters) return '';
  return node.parameters.map(p => (p.type ? p.type.getText() : p.name.getText())).join(',');
}

function isExported(node) {
  return !!(node.modifiers && node.modifiers.some(m =>
    m.kind === ts.SyntaxKind.ExportKeyword || m.kind === ts.SyntaxKind.DefaultKeyword));
}

function modifiers(node) {
  const out = [];
  if (isExported(node)) out.push('exported');
  (node.modifiers || []).forEach(m => {
    if (m.kind === ts.SyntaxKind.StaticKeyword) out.push('static');
    if (m.kind === ts.SyntaxKind.AsyncKeyword) out.push('async');
  });
  return out;
}

// Global/library generics are never repo types (S5.28).
const BUILTIN_TYPES = new Set(['Promise', 'PromiseLike', 'Array', 'ReadonlyArray', 'Record', 'Partial', 'Required',
  'Readonly', 'Pick', 'Omit', 'Exclude', 'Extract', 'NonNullable', 'ReturnType', 'Parameters', 'InstanceType',
  'Awaited', 'Map', 'Set', 'WeakMap', 'WeakSet', 'Date', 'Error', 'RegExp', 'Function', 'Object', 'String', 'Number',
  'Boolean', 'Symbol', 'BigInt', 'Iterable', 'Iterator', 'AsyncIterable', 'AsyncIterator', 'Generator',
  'ArrayLike', 'Uint8Array', 'Buffer', 'JSX']);

function typeParamsAround(node) {
  const names = new Set();
  for (let n = node; n; n = n.parent) {
    (n.typeParameters || []).forEach(tp => names.add(tp.name.text));
  }
  return names;
}

function callTargets(node) {
  const out = new Set();
  const typeParams = typeParamsAround(node);
  (function walk(n) {
    if (ts.isCallExpression(n)) {
      const e = n.expression;
      // Bare qualified name (no arity) per CONTRACT.md, so Dylext's edge resolver can match it.
      if (ts.isIdentifier(e)) out.add(e.text);
      else if (ts.isPropertyAccessExpression(e)) out.add(e.getText());
    } else if (ts.isTypeReferenceNode(n)) {
      const tn = n.typeName;
      const name = ts.isQualifiedName(tn) ? tn.right.text : tn.text;
      if (name && !BUILTIN_TYPES.has(name) && !typeParams.has(name) && !typeParamsAround(n).has(name)) {
        out.add('^*.' + name);   // type reference, bound by unique simple name (CONTRACT.md)
      }
    }
    ts.forEachChild(n, walk);
  })(node);
  return [...out];
}

// S5.28 part 3: relationship targets.
const VERBS = { get: 'GET', post: 'POST', put: 'PUT', delete: 'DELETE', patch: 'PATCH', all: 'ANY' };
const NEST = { Get: 'GET', Post: 'POST', Put: 'PUT', Delete: 'DELETE', Patch: 'PATCH', All: 'ANY' };

function decoratorsOf(n) {
  return (ts.canHaveDecorators && ts.canHaveDecorators(n) ? ts.getDecorators(n) : n.decorators) || [];
}

function decoratorCall(d) {
  const e = d.expression;
  if (!ts.isCallExpression(e) || !ts.isIdentifier(e.expression)) return null;
  const arg = e.arguments[0];
  return { name: e.expression.text, path: arg && ts.isStringLiteralLike(arg) ? arg.text : '' };
}

function joinRoute(prefix, path) {
  const j = ('/' + prefix + '/' + path).replace(/\/+/g, '/');
  return j.length > 1 && j.endsWith('/') ? j.slice(0, -1) : j;
}

// express/koa style `x.get('/path', ...)` calls inside `node`, not descending into nested functions.
function routeCalls(node, sf) {
  const out = [];
  (function walk(n) {
    if (n !== node && (ts.isFunctionLike(n) || ts.isClassLike(n))) return;
    if (ts.isCallExpression(n) && ts.isPropertyAccessExpression(n.expression) && n.arguments.length >= 2) {
      const verb = VERBS[n.expression.name.text];
      const a = n.arguments[0];
      if (verb && ts.isStringLiteralLike(a) && a.text.startsWith('/')) out.push('@endpoint:' + verb + ' ' + a.text);
    }
    ts.forEachChild(n, walk);
  })(node);
  return out;
}

function heritage(cls) {
  const out = [];
  (cls.heritageClauses || []).forEach(h => h.types.forEach(t => {
    const e = t.expression;
    const n = ts.isIdentifier(e) ? e.text : ts.isPropertyAccessExpression(e) ? e.name.text : null;
    if (n) out.push('<:*.' + n);
  }));
  return out;
}

function isSpecFile(filePath) {
  return /\.(test|spec)\.[cm]?[jt]sx?$/.test(filePath || '');
}

function parse(filePath, source) {
  const sf = ts.createSourceFile(filePath || 'f.ts', source, ts.ScriptTarget.Latest, true,
    (filePath || '').endsWith('x') ? ts.ScriptKind.TSX : undefined);
  const symbols = [];
  const imports = [];

  function sym(kind, name, symbolPath, signature, node, extra) {
    symbols.push(Object.assign({
      kind, name, symbolPath, signature,
      docFirstLine: firstDocLine(node),
      startLine: lineOf(sf, node.getStart(sf)),
      endLine: lineOf(sf, node.getEnd()),
    }, extra || {}));
  }

  function member(owner, m, prefix) {
    const nm = m.name ? m.name.getText(sf) : '';
    const rel = [];
    if (m.modifiers && m.modifiers.some(x => x.kind === ts.SyntaxKind.OverrideKeyword)) rel.push('@overrides:' + nm);
    decoratorsOf(m).map(decoratorCall).filter(d => d && NEST[d.name])
      .forEach(d => rel.push('@endpoint:' + NEST[d.name] + ' ' + joinRoute(prefix || '', d.path)));
    rel.push(...routeCalls(m, sf));
    if (ts.isConstructorDeclaration(m)) {
      sym('CONSTRUCTOR', 'constructor', owner + '#constructor(' + params(m) + ')',
        'constructor(' + params(m) + ')', m, { receiver: owner, callTargets: callTargets(m) });
    } else if (ts.isMethodDeclaration(m) || ts.isMethodSignature(m)
               || ts.isGetAccessor(m) || ts.isSetAccessor(m)) {
      const ret = m.type ? ': ' + m.type.getText(sf) : '';
      sym('METHOD', nm, owner + '#' + nm + '(' + params(m) + ')',
        nm + '(' + params(m) + ')' + ret, m,
        { receiver: owner, returnType: m.type ? m.type.getText(sf) : undefined,
          modifiers: modifiers(m), callTargets: callTargets(m).concat(rel) });
    } else if (ts.isPropertyDeclaration(m) || ts.isPropertySignature(m)) {
      const t = m.type ? ': ' + m.type.getText(sf) : '';
      sym('FIELD', nm, owner + '#' + nm, nm + t, m,
        { receiver: owner, returnType: m.type ? m.type.getText(sf) : undefined, callTargets: callTargets(m) });
    }
  }

  function isFnLike(n) {
    return n && (ts.isArrowFunction(n) || ts.isFunctionExpression(n));
  }

  function isDefaultExport(node) {
    return !!(node.modifiers && node.modifiers.some(m => m.kind === ts.SyntaxKind.DefaultKeyword));
  }

  // A value binding: function-valued -> METHOD (params + call edges), otherwise FIELD.
  function emitValue(name, init, exported, node) {
    if (isFnLike(init)) {
      const ret = init.type ? ': ' + init.type.getText(sf) : '';
      const mods = [];
      if (exported) mods.push('exported');
      (init.modifiers || []).forEach(m => {
        if (m.kind === ts.SyntaxKind.AsyncKeyword) mods.push('async');
      });
      sym('METHOD', name, name + '(' + params(init) + ')',
        'const ' + name + ' = (' + params(init) + ')' + ret + ' =>', node,
        { returnType: init.type ? init.type.getText(sf) : undefined,
          modifiers: mods, callTargets: callTargets(init).concat(routeCalls(init, sf)) });
    } else {
      const t = node && node.type ? ': ' + node.type.getText(sf) : '';
      sym('FIELD', name, name, name + t, node, { modifiers: exported ? ['exported'] : [] });
    }
  }

  const moduleTargets = [];
  sf.statements.forEach(st => {
    if (ts.isImportDeclaration(st) && st.moduleSpecifier) {
      const from = st.moduleSpecifier.getText(sf).replace(/['"]/g, '');
      imports.push(from);
      const c = st.importClause;
      if (c && c.name) moduleTargets.push('@import:' + from + '.' + c.name.text);
      if (c && c.namedBindings && ts.isNamedImports(c.namedBindings)) {
        c.namedBindings.elements.forEach(e => moduleTargets.push('@import:' + from + '.' + e.name.text));
      }
    } else if (ts.isClassDeclaration(st) && (st.name || isDefaultExport(st))) {
      const n = st.name ? st.name.text : 'default';
      const ctrl = decoratorsOf(st).map(decoratorCall).find(d => d && d.name === 'Controller');
      sym('CLASS', n, n, 'class ' + n, st, { modifiers: modifiers(st), callTargets: heritage(st) });
      st.members.forEach(m => member(n, m, ctrl ? ctrl.path : null));
    } else if (ts.isInterfaceDeclaration(st) && st.name) {
      const n = st.name.text;
      sym('INTERFACE', n, n, 'interface ' + n, st, { modifiers: modifiers(st) });
      st.members.forEach(m => member(n, m));
    } else if (ts.isTypeAliasDeclaration(st) && st.name) {
      // No neutral TYPE kind in the contract; a named type maps to CLASS (as Go's `type`).
      const n = st.name.text;
      sym('CLASS', n, n, 'type ' + n, st, { modifiers: modifiers(st) });
    } else if (ts.isEnumDeclaration(st) && st.name) {
      const n = st.name.text;
      sym('ENUM', n, n, 'enum ' + n, st, { modifiers: modifiers(st) });
    } else if (ts.isFunctionDeclaration(st) && (st.name || isDefaultExport(st))) {
      const n = st.name ? st.name.text : 'default';
      const ret = st.type ? ': ' + st.type.getText(sf) : '';
      sym('METHOD', n, n + '(' + params(st) + ')', 'function ' + n + '(' + params(st) + ')' + ret, st,
        { returnType: st.type ? st.type.getText(sf) : undefined,
          modifiers: modifiers(st), callTargets: callTargets(st).concat(routeCalls(st, sf)) });
    } else if (ts.isVariableStatement(st)) {
      const exported = isExported(st);
      st.declarationList.declarations.forEach(d => {
        emitValue(d.name.getText(sf), d.initializer, exported, d);
      });
    } else if (ts.isExportAssignment(st) && st.expression) {
      // `export default <expr>` (arrow/function/other value)
      emitValue('default', st.expression, true, st);
    } else if (ts.isExpressionStatement(st) && !ts.isBinaryExpression(st.expression)) {
      moduleTargets.push(...routeCalls(st, sf));
      const e = st.expression;
      if (isSpecFile(filePath) && ts.isCallExpression(e) && ts.isIdentifier(e.expression)
          && e.expression.text === 'describe' && e.arguments[0] && ts.isStringLiteralLike(e.arguments[0])
          && /^[A-Za-z_$][\w$]*$/.test(e.arguments[0].text)) {
        moduleTargets.push('@tests:*.' + e.arguments[0].text);
      }
    } else if (ts.isExpressionStatement(st) && ts.isBinaryExpression(st.expression)
               && st.expression.operatorToken.kind === ts.SyntaxKind.EqualsToken) {
      // CommonJS: module.exports.X = ... / exports.X = ... / module.exports = function(){}
      const lhs = st.expression.left, rhs = st.expression.right;
      if (ts.isPropertyAccessExpression(lhs)) {
        const base = lhs.expression.getText(sf);
        if (base === 'module.exports' || base === 'exports') {
          emitValue(lhs.name.getText(sf), rhs, true, st);
        } else if (lhs.getText(sf) === 'module.exports' && isFnLike(rhs)) {
          emitValue(rhs.name && rhs.name.text ? rhs.name.text : 'default', rhs, true, st);
        }
      }
    }
  });

  symbols.unshift({
    kind: 'MODULE', name: (filePath || 'module').split('/').pop(), symbolPath: '<module>',
    signature: symbols.map(s => s.signature).join('\n'),
    docFirstLine: '', startLine: 1, endLine: lineOf(sf, source.length),
    imports: imports, callTargets: moduleTargets,
  });
  return symbols;
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'content-type': 'application/json' });
    return res.end('{"status":"UP","tier":"T2"}');
  }
  if (req.method === 'POST' && req.url === '/parse') {
    let body = '';
    req.on('data', c => { body += c; });
    req.on('end', () => {
      let symbols = [];
      let parseOk = true;
      try {
        const j = JSON.parse(body);
        symbols = parse(j.filePath || 'f.ts', j.source || '');
      } catch (e) {
        parseOk = false;
        symbols = [];
      }
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ symbols, parseOk }));
    });
    return;
  }
  res.writeHead(404);
  res.end();
});

if (require.main === module) {
  server.listen(PORT, () => console.log('ts-parser on ' + PORT));
}

module.exports = { parse };
