# Symbolic verification

## Purpose

Specifies path-sensitive symbolic verification and the interpretation of its results.

## Scope

Covers path exploration, SMT encoding, solver orchestration and evidence.

## Verification method

For each supported function path, avntSD substitutes assignments into the symbolic environment, accumulates branch conditions, and forms a query for a feasible execution in which the required property is false. Z3 evaluates the resulting SMT-LIB2 script. A SAT model is retained as evidence; UNSAT means the negated property is impossible within that encoded path. Timeouts, solver errors, missing values, unsupported operations and incomplete path exploration remain `INCONCLUSIVE`.

## Two semantic paths

### Clang-typed source IR

When IR contains Clang-derived type metadata, `SymbolicVerifier` uses the `TypedSmtLib` QF_BV encoder under the verified LP64 target profile. The currently supported expression grammar includes integer literals within the supported `int` range, typed variables, unary negation and logical not, addition, subtraction, multiplication, comparisons and logical conjunction/disjunction. Assignment, store, load and return conversions are represented with explicit IR casts before SMT encoding.

Signed addition, subtraction, multiplication and unary negation produce definedness checks. A feasible signed-overflow execution is reported as `CPP_UNDEFINED_BEHAVIOR`; property verification is performed only under the condition that these modeled operations are defined. Unsigned operations use modular bit-vector arithmetic. Narrowing conversions keep the destination width, and integral promotions/usual arithmetic conversions use the LP64 profile.

The frontend validates the compiler ABI before lowering. Other targets are rejected at source ingestion. Unsupported expression constructs or unknown type spellings are inconclusive; they are not converted to mathematical integers as a fallback.

### Legacy hand-authored IR

IR without type metadata continues to use SMT mathematical integers for compatibility with v0.1 and subsequent hand-authored examples. This path is useful for abstract properties, but it does not reproduce C++ fixed-width overflow or conversion behavior. Reports list this assumption. Do not treat a legacy mathematical-integer proof as a C++ integer-semantics proof.

## Memory and alias subset

The typed source path models a local scalar location when Clang lowering observes `&local`, pointer copies, scalar loads and scalar stores. Symbolic states carry pointer-target sets and heap expressions. A store through a singleton known target updates that memory cell and the corresponding scalar environment; a direct scalar assignment also updates an already-known alias cell. Reads through unknown, external or may-alias pointers remain inconclusive. Pointer arithmetic, arrays, fields, globals, references, lifetime, null-dereference safety and ownership are not established.

## Control flow and loops

The verifier enumerates supported acyclic CFG paths with finite path and depth bounds. A cycle causes incomplete exploration. Semantic inspection emits explicitly unproved candidates for monotone unit-step scalar-loop patterns with a single conditional header and dominating initialization; this is not a proof and is not integrated as a cyclic symbolic summary. `loop-check` remains a separate induction-obligation engine for an explicitly supplied precondition, invariant, transition and exit property. It checks initiation, preservation and exit, but does not infer invariants from arbitrary C++ loops.

## Calls

The legacy untyped-IR verifier may substitute complete acyclic scalar summaries from the same module. Clang-typed source calls can use same-module summaries only when the callee is an acyclic, side-effect-free integral scalar path. Argument values are cast to the callee parameter types, internal assignment and return conversions are retained, and evaluated expressions from the callee contribute overflow obligations in the caller. Branching callees, recursive calls, external calls, pointer/memory effects, unsupported statements, and non-integral contracts remain inconclusive. This avoids mixing fixed-width source values with summaries built under mathematical-integer assumptions. Cross-translation-unit calls and whole-program global/heap effects remain outside the typed call contract.

## Evidence, model and replay

Each query is tagged with a phase such as precondition feasibility, path feasibility, signed-overflow check or property counterexample. The `solverQueries` ledger lists every query sent to the solver in execution order, including the precondition query and queries that ran before an early `INCONCLUSIVE` result. The report records the exact SMT text, path, solver version, model, IR hash, source hash, rule hash and semantic assumptions. For typed models, BitVector values are decoded with the source parameter's width and signedness before replay.

`verify --replay --unsafe-allow-native-execution` compiles a temporary harness and uses UBSan. This can corroborate a scalar counterexample or reveal native undefined behavior. It is not a sandbox, and it does not recreate arbitrary memory state or all compiler build flags. Only replay trusted code inside a separate OS/container isolation boundary.

## Reading verdicts

- `VERIFIED`: the selected property was established for every explored feasible path under the listed model and assumptions.
- `VIOLATION`: the solver found a defined property counterexample or a modeled source execution with undefined behavior.
- `INCONCLUSIVE`: the analysis could not establish a result because of unsupported semantics, unknown state, cycles, incomplete paths, or solver limitations.

No result constitutes a whole-program security certification. A project-wide clean report does not prove the absence of vulnerabilities outside the selected rules and supported frontend subset.
