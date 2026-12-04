package main

import (
	"encoding/json"
	"go/parser"
	"go/token"
	"os"
	"strings"
	"testing"
)

func find(syms []symbol, name string) *symbol {
	for i := range syms {
		if syms[i].Name == name {
			return &syms[i]
		}
	}
	return nil
}

func TestPlainFunction(t *testing.T) {
	syms := extract("package p\n\n// Greet greets.\nfunc Greet(name string) string { return hi(name) }\n")
	fn := find(syms, "Greet")
	if fn == nil {
		t.Fatal("Greet not found")
	}
	if fn.Kind != "METHOD" || fn.SymbolPath != "Greet" {
		t.Fatalf("got kind=%s path=%s", fn.Kind, fn.SymbolPath)
	}
	if fn.Signature != "func Greet(name string) string" {
		t.Fatalf("signature: %q", fn.Signature)
	}
	if fn.DocFirstLine != "Greet greets." {
		t.Fatalf("doc: %q", fn.DocFirstLine)
	}
	if len(fn.CallTargets) == 0 || fn.CallTargets[0] != "hi" {
		t.Fatalf("callTargets: %v", fn.CallTargets)
	}
}

func TestReceiverMethodPath(t *testing.T) {
	syms := extract("package p\ntype Server struct{}\nfunc (s *Server) Start(port int) {}\n")
	m := find(syms, "Start")
	if m == nil || m.SymbolPath != "Server#Start" {
		t.Fatalf("receiver method path wrong: %+v", m)
	}
	srv := find(syms, "Server")
	if srv == nil || srv.Kind != "CLASS" {
		t.Fatalf("struct should be CLASS: %+v", srv)
	}
}

func TestInterfaceKind(t *testing.T) {
	syms := extract("package p\ntype Reader interface { Read() int }\n")
	r := find(syms, "Reader")
	if r == nil || r.Kind != "INTERFACE" {
		t.Fatalf("interface kind wrong: %+v", r)
	}
}

func TestSyntaxErrorReturnsNil(t *testing.T) {
	if extract("package p\nfunc (") != nil {
		t.Fatal("expected nil on parse error")
	}
}

func TestEmptyPackageHasNoSymbols(t *testing.T) {
	if len(extract("package p\n")) != 0 {
		t.Fatal("expected no symbols")
	}
}

type expectedSymbol struct {
	Kind, Name, SymbolPath, Signature, DocFirstLine, FqName, Receiver, ReturnType string
	Modifiers, CallTargets                                                        []string
}

func TestConformanceFixture(t *testing.T) {
	src, err := os.ReadFile("../conformance/sample.go")
	if err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile("../conformance/sample.go.expected.json")
	if err != nil {
		t.Fatal(err)
	}
	var exp struct {
		Symbols       []map[string]interface{} `json:"symbols"`
		ModuleImports []string                 `json:"moduleImports"`
	}
	if err := json.Unmarshal(raw, &exp); err != nil {
		t.Fatal(err)
	}
	got := map[string]symbol{}
	for _, s := range extract(string(src)) {
		got[s.SymbolPath] = s
	}
	for _, e := range exp.Symbols {
		path := e["symbolPath"].(string)
		s, ok := got[path]
		if !ok {
			t.Fatalf("missing symbol %s", path)
		}
		check := func(field, want, have string) {
			if want != "" && want != have {
				t.Errorf("%s.%s: want %q got %q", path, field, want, have)
			}
		}
		check("kind", str2(e, "kind"), s.Kind)
		check("signature", str2(e, "signature"), s.Signature)
		check("docFirstLine", str2(e, "docFirstLine"), s.DocFirstLine)
		check("fqName", str2(e, "fqName"), s.FqName)
		check("receiver", str2(e, "receiver"), s.Receiver)
		check("returnType", str2(e, "returnType"), s.ReturnType)
		if want := strSlice(e, "callTargets"); want != nil {
			if strings.Join(want, ",") != strings.Join(s.CallTargets, ",") {
				t.Errorf("%s.callTargets: want %v got %v", path, want, s.CallTargets)
			}
		}
		if want := strSlice(e, "modifiers"); want != nil {
			if strings.Join(want, ",") != strings.Join(s.Modifiers, ",") {
				t.Errorf("%s.modifiers: want %v got %v", path, want, s.Modifiers)
			}
		}
	}
	// module imports
	fset := token.NewFileSet()
	file, _ := parser.ParseFile(fset, "src.go", string(src), parser.ParseComments)
	if got := strings.Join(moduleImports(file), ","); got != strings.Join(exp.ModuleImports, ",") {
		t.Errorf("moduleImports: want %v got %v", exp.ModuleImports, moduleImports(file))
	}
}

func str2(m map[string]interface{}, k string) string {
	if v, ok := m[k].(string); ok {
		return v
	}
	return ""
}

func strSlice(m map[string]interface{}, k string) []string {
	v, ok := m[k].([]interface{})
	if !ok {
		return nil
	}
	out := []string{}
	for _, e := range v {
		out = append(out, e.(string))
	}
	return out
}

// S5.28: parameter, result, local, literal and field types are ^*.Name type references; builtins and the receiver are not.
func TestTypeReferences(t *testing.T) {
	syms := extract("package p\ntype Server struct{ store *Store; byID map[string]Order }\n" +
		"func (s *Server) Save(o Order, n int) (*Receipt, error) { var c Cache; _ = c; _ = []Item{}; return nil, nil }\n")
	has := func(ts []string, want string) bool {
		for _, x := range ts {
			if x == want {
				return true
			}
		}
		return false
	}
	save := find(syms, "Save")
	for _, want := range []string{"^*.Order", "^*.Receipt", "^*.Cache", "^*.Item"} {
		if !has(save.CallTargets, want) {
			t.Fatalf("%s missing in %v", want, save.CallTargets)
		}
	}
	for _, not := range []string{"^*.int", "^*.error", "^*.Server"} {
		if has(save.CallTargets, not) {
			t.Fatalf("%s must not be a type reference: %v", not, save.CallTargets)
		}
	}
	if st := find(syms, "store"); st == nil || !has(st.CallTargets, "^*.Store") {
		t.Fatalf("field type ref missing: %+v", st)
	}
	if by := find(syms, "byID"); by == nil || !has(by.CallTargets, "^*.Order") {
		t.Fatalf("map value type ref missing: %+v", by)
	}
}

func targetsOf(syms []symbol, path string) []string {
	for _, s := range syms {
		if s.SymbolPath == path {
			return s.CallTargets
		}
	}
	return nil
}

func hasTarget(ts []string, want string) bool {
	for _, t := range ts {
		if t == want {
			return true
		}
	}
	return false
}

func TestRelationships(t *testing.T) {
	src := "package api\n\nimport (\n\t\"net/http\"\n\tg \"github.com/gin-gonic/gin\"\n)\n\n" +
		"func Routes(r *g.Engine) {\n\thttp.HandleFunc(\"/health\", health)\n\tr.GET(\"/orders/:id\", get)\n" +
		"\thttp.HandleFunc(\"POST /orders\", create)\n}\n"
	syms := buildSymbols(src, "api/routes.go")
	mod := targetsOf(syms, "<module>")
	for _, want := range []string{"@import:net/http.http", "@import:github.com/gin-gonic/gin.g"} {
		if !hasTarget(mod, want) {
			t.Errorf("module targets %v miss %s", mod, want)
		}
	}
	routes := targetsOf(syms, "Routes")
	for _, want := range []string{"@endpoint:ANY /health", "@endpoint:GET /orders/:id", "@endpoint:POST /orders"} {
		if !hasTarget(routes, want) {
			t.Errorf("Routes targets %v miss %s", routes, want)
		}
	}
}

func TestTestFunctionsTargetTheirSubject(t *testing.T) {
	src := "package order\n\nimport \"testing\"\n\nfunc TestTotal(t *testing.T) {}\nfunc TestOrder_Save(t *testing.T) {}\nfunc helper() {}\n"
	syms := buildSymbols(src, "order/order_test.go")
	if !hasTarget(targetsOf(syms, "TestTotal"), "@tests:*.Total") {
		t.Errorf("TestTotal: %v", targetsOf(syms, "TestTotal"))
	}
	if !hasTarget(targetsOf(syms, "TestOrder_Save"), "@tests:*.Order") {
		t.Errorf("TestOrder_Save: %v", targetsOf(syms, "TestOrder_Save"))
	}
	plain := buildSymbols(src, "order/order.go")
	if hasTarget(targetsOf(plain, "TestTotal"), "@tests:*.Total") {
		t.Errorf("not a _test.go file")
	}
}
