package main

// S5.28 part 3: IMPORTS, TESTS and EXPOSES_ENDPOINT targets (Go has no explicit overrides).

import (
	"go/ast"
	"go/token"
	"strconv"
	"strings"
)

var routeVerbs = map[string]string{
	"GET": "GET", "POST": "POST", "PUT": "PUT", "DELETE": "DELETE", "PATCH": "PATCH", "HEAD": "HEAD",
	"OPTIONS": "OPTIONS", "Get": "GET", "Post": "POST", "Put": "PUT", "Delete": "DELETE", "Patch": "PATCH",
	"Head": "HEAD", "Options": "OPTIONS",
}

func importTargets(file *ast.File) []string {
	out := []string{}
	for _, imp := range file.Imports {
		path := strings.Trim(imp.Path.Value, `"`)
		name := path[strings.LastIndex(path, "/")+1:]
		if imp.Name != nil {
			name = imp.Name.Name
		}
		if name == "_" || name == "." {
			continue
		}
		out = append(out, "@import:"+path+"."+name)
	}
	return out
}

// endpointTargets finds net/http (HandleFunc/Handle, incl. Go 1.22 "VERB /path") and gin/echo/chi style registrations.
func endpointTargets(fn *ast.FuncDecl) []string {
	out := []string{}
	if fn.Body == nil {
		return out
	}
	ast.Inspect(fn.Body, func(n ast.Node) bool {
		call, ok := n.(*ast.CallExpr)
		if !ok || len(call.Args) < 2 {
			return true
		}
		sel, ok := call.Fun.(*ast.SelectorExpr)
		if !ok {
			return true
		}
		lit, ok := call.Args[0].(*ast.BasicLit)
		if !ok || lit.Kind != token.STRING {
			return true
		}
		path, err := strconv.Unquote(lit.Value)
		if err != nil {
			return true
		}
		name := sel.Sel.Name
		if name == "HandleFunc" || name == "Handle" {
			verb := "ANY"
			if i := strings.Index(path, " "); i > 0 && strings.ToUpper(path[:i]) == path[:i] {
				verb, path = path[:i], strings.TrimSpace(path[i+1:])
			}
			out = append(out, "@endpoint:"+verb+" "+path)
		} else if verb, ok := routeVerbs[name]; ok && strings.HasPrefix(path, "/") {
			out = append(out, "@endpoint:"+verb+" "+path)
		}
		return true
	})
	return out
}

// testSubject: TestFoo -> Foo, TestFoo_Bar -> Foo (only in _test.go files, receiver-less funcs).
func testSubject(name string) string {
	if !strings.HasPrefix(name, "Test") || len(name) <= 4 {
		return ""
	}
	subject := name[4:]
	if i := strings.Index(subject, "_"); i > 0 {
		subject = subject[:i]
	}
	if subject == "" || strings.ToUpper(subject[:1]) != subject[:1] {
		return ""
	}
	return subject
}

func addTestTargets(members []symbol, filePath string) {
	if !strings.HasSuffix(filePath, "_test.go") {
		return
	}
	for i := range members {
		m := &members[i]
		if m.Kind != "METHOD" || m.Receiver != "" {
			continue
		}
		if subject := testSubject(m.Name); subject != "" {
			m.CallTargets = append(m.CallTargets, "@tests:*."+subject)
		}
	}
}
