# Normalized IR format

## Purpose

Defines the normalized, frontend-independent IR exchange format.

## Scope

Covers the JSON schema, optional type metadata and compatibility rules for legacy modules.

The IR JSON schema is frontend-independent. Older files may omit `types` and `returnType`; they remain loadable as legacy, untyped IR. The absence of metadata is not interpreted as `int`.

```json
{
  "module": "sample.cpp",
  "source": "/workspace/sample.cpp",
  "functions": [
    {
      "name": "update",
      "symbol": "_Z6updatei",
      "linkage": "external",
      "params": ["input"],
      "entry": "b0",
      "returnType": {"spelling": "int", "kind": "integer", "bits": 32, "signed": true},
      "types": {
        "input": {"spelling": "int", "kind": "integer", "bits": 32, "signed": true},
        "value": {"spelling": "int", "kind": "integer", "bits": 32, "signed": true},
        "pointer": {"spelling": "int *", "kind": "pointer", "bits": 0, "signed": false, "pointee": "int"}
      },
      "blocks": [
        {"id": "b0", "stmts": [
          {"op": "assign", "var": "value", "expr": "input + 1", "line": 4, "col": 5},
          {"op": "address_of", "pointer": "pointer", "location": "value", "line": 5, "col": 5},
          {"op": "store", "pointer": "pointer", "expr": "value + 1", "line": 6, "col": 5}
        ], "term": {"kind": "return", "expr": "value", "line": 7, "col": 5}}
      ]
    }
  ]
}
```

## Build provenance metadata

The optional top-level `build` object uses schema `avntsd-ir-build-metadata/1`. The Clang frontend emits:

- `sourceSha256`: SHA-256 of the original source bytes decoded and read for this translation unit; it is distinct from the IR document hash.
- `compiler` and `compilerVersion`: the configured compiler driver and its reported first version line.
- `language` and `standard`: the selected frontend language mode (`c`/`c++`) and enforced language standard (`c17`/`c++17`).
- `targetAbi`: Clang's target triple combined with the LP64, signed-`char`, signed-`int`-based-`wchar_t` profile required by this frontend.
- `compileFingerprint`: SHA-256 over compiler identity/version, language mode, standard, target ABI profile, normalized working directory, and the ordered frontend argument vector.

The fingerprint deliberately favors false incompatibility over unsafe merging: semantically equivalent but differently spelled compiler arguments or working directories may produce different fingerprints. Missing or empty provenance is retained as unknown and never authorizes cross-translation-unit aggregation. Legacy or authored IR may omit `build` and remains loadable, but its module is isolated from cross-TU merge groups.

## Function metadata

- `name`, `params`, `entry`, and `blocks` define the function and CFG.
- `symbol` is an optional frontend-derived canonical linkage identity. Clang C++ mangled names distinguish overloads; C names use their external symbol spelling. Internal-linkage symbols are translation-unit-qualified. Legacy IR without `symbol` falls back to the display name and therefore has weaker cross-TU resolution.
- `linkage` is optional and currently records `internal`, `external`, or `unknown`. It is descriptive metadata; it does not claim full linker or ODR semantics.
- `types` maps each known variable to `spelling`, `kind`, `bits`, `signed`, and optionally `pointee`.
- `returnType` stores the return type using the same value-type record.
- `kind` is `integer`, `pointer`, or `unknown`. Integer widths are mandatory when kind is `integer`. Pointer width is intentionally not used as a scalar integer width.
- Source `line` and `col` values are optional non-negative coordinates. Legacy v0.1 modules without columns remain readable.

## Statements and terminators

Statements: `assign{var,expr}`, `call{var?,callee,calleeSymbol?,args}`, `address_of{pointer,location}`, `pointer_copy{pointer,source}`, `load{target,pointer}`, `store{pointer,expr}`, `heap_address{pointer,object}`, `heap_field{pointer,source,field,unionMember}`, `heap_index{pointer,source,index?,boundsProven}`, `heap_load{target,pointer}`, `heap_store{pointer,expr}`, `allocate{pointer,site}`, `deallocate{pointer}`, and `unsupported{text}`. Terminators: `goto{target}`, `branch{cond,then,else}`, and `return{expr?}`.

`call.callee` is the display name; optional `call.calleeSymbol` carries the Clang-derived canonical target identity when available. `heap_index.index` is omitted for a symbolic/wildcard index. `boundsProven` is true only when the frontend established the index is within a statically known local-array extent. A pointer subscript or symbolic index without a discharged range proof carries `boundsProven=false`; the symbolic verifier marks that path inconclusive. Constant out-of-range local-array indices are rejected during lowering.

A frontend must not silently omit an operation it cannot lower. Use an explicit unsupported diagnostic or exclude the function. Unknown/may-alias memory operations cannot be considered harmless.

## Compatibility and trust

The IR is a normalized representation, not an independent proof of faithful lowering. A `VERIFIED` result is conditional on this representation matching the source. Imported IR should be retained with a source hash, frontend version and compiler configuration. See `docs/specification/SYMBOLIC_VERIFICATION.md` for the distinct legacy and typed execution paths.
