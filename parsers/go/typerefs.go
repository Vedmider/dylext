package main

import "go/ast"

// Go's predeclared types are never repo types (S5.28).
var builtinTypes = map[string]bool{"bool": true, "byte": true, "complex64": true, "complex128": true, "error": true,
	"float32": true, "float64": true, "int": true, "int8": true, "int16": true, "int32": true, "int64": true,
	"rune": true, "string": true, "uint": true, "uint8": true, "uint16": true, "uint32": true, "uint64": true,
	"uintptr": true, "any": true, "comparable": true}

// typeNames collects the named types inside a type expression (*T, []T, map[K]V, chan T, pkg.T, T[U]).
func typeNames(e ast.Expr, add func(string)) {
	switch t := e.(type) {
	case *ast.Ident:
		if !builtinTypes[t.Name] {
			add(t.Name)
		}
	case *ast.SelectorExpr:
		add(t.Sel.Name)
	case *ast.StarExpr:
		typeNames(t.X, add)
	case *ast.ArrayType:
		typeNames(t.Elt, add)
	case *ast.MapType:
		typeNames(t.Key, add)
		typeNames(t.Value, add)
	case *ast.ChanType:
		typeNames(t.Value, add)
	case *ast.Ellipsis:
		typeNames(t.Elt, add)
	case *ast.IndexExpr:
		typeNames(t.X, add)
		typeNames(t.Index, add)
	case *ast.IndexListExpr:
		typeNames(t.X, add)
		for _, i := range t.Indices {
			typeNames(i, add)
		}
	case *ast.FuncType:
		fieldTypes(t.Params, add)
		fieldTypes(t.Results, add)
	}
}

func fieldTypes(fl *ast.FieldList, add func(string)) {
	if fl == nil {
		return
	}
	for _, f := range fl.List {
		typeNames(f.Type, add)
	}
}

func refAdder(skip map[string]bool) (func(string), *[]string) {
	seen := map[string]bool{}
	out := []string{}
	return func(name string) {
		if !skip[name] && !seen[name] {
			seen[name] = true
			out = append(out, "^*."+name)
		}
	}, &out
}

// typeRefs: ^*.Name for parameter, result, local, composite-literal and assertion types; the receiver is the owner.
func typeRefs(fn *ast.FuncDecl) []string {
	typeParams := map[string]bool{}
	if fn.Type.TypeParams != nil {
		for _, f := range fn.Type.TypeParams.List {
			for _, n := range f.Names {
				typeParams[n.Name] = true
			}
		}
	}
	add, out := refAdder(typeParams)
	fieldTypes(fn.Type.Params, add)
	fieldTypes(fn.Type.Results, add)
	if fn.Body != nil {
		ast.Inspect(fn.Body, func(n ast.Node) bool {
			switch x := n.(type) {
			case *ast.ValueSpec:
				if x.Type != nil {
					typeNames(x.Type, add)
				}
			case *ast.CompositeLit:
				if x.Type != nil {
					typeNames(x.Type, add)
				}
			case *ast.TypeAssertExpr:
				if x.Type != nil {
					typeNames(x.Type, add)
				}
			}
			return true
		})
	}
	return *out
}

// fieldRefs: the named types of one struct field's type.
func fieldRefs(e ast.Expr) []string {
	add, out := refAdder(nil)
	typeNames(e, add)
	return *out
}
