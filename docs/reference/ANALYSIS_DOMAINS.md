# Analysis domains

## Purpose

Inventories the analysis models implemented in avntSD and states where each model stops being authoritative.

## Scope

Covers integer semantics, memory, loops, calls and replay. Source-level coverage is defined by the language coverage registry.

This document describes the analysis models that are implemented in avntSD and, more importantly, the point at which each model stops being authoritative. A model API is not equivalent to source-level coverage. The semantic core is the boundary between Clang-derived source facts, normalized IR, symbolic state, solver encoding, and evidence.

## 1. Typed C++ integer semantics

The Clang frontend records the spelling, category, width, signedness, and pointee spelling of supported source types. The current source profile is LP64. Before lowering, the frontend checks Clang's predefined target macros against the expected profile. A mismatch is rejected rather than silently assigned the wrong widths.

The typed symbolic encoder uses `QF_BV`. It applies the supported integral promotions and usual arithmetic conversions, and models assignment, load, store, and return conversions. For the accepted LP64 profile, the distinct character types use the conversion ranks of their underlying standard integer types; the frontend checks that `wchar_t` is represented as `int` before applying that rank. The currently encoded arithmetic subset includes unary negation, addition, subtraction, and multiplication; comparisons and logical conjunction/disjunction are also represented. Signed overflow is a separate definedness obligation. Unsigned arithmetic follows bit-vector modular semantics. Narrowing conversions preserve the destination width.

The model is not the complete C++ abstract machine. Division, remainder, shifts, bitwise operations, enums, arbitrary casts, floating-point operations, templates, overloaded operators, all literal typing rules, and implementation-specific extensions are not fully represented. A source expression outside the encoder grammar must be reported as unsupported or inconclusive. Do not coerce it to mathematical integers and call the result a C++ proof.

## 2. Local memory and aliasing

The source-to-IR path currently lowers a narrow local-scalar subset:

- address-of a local scalar (`p = &x`);
- copying a local pointer (`q = p`);
- loading through a pointer (`x = *p`);
- storing through a pointer (`*p = value`);
- returning a value loaded through a known local pointer.

The `semantic.AbstractHeap` domain models object identities and field/index paths, finite may-points-to sets, unknown targets, `MUST_ALIAS` / `NO_ALIAS` / `MAY_ALIAS`, strong and weak updates, lifetime state, join, partial order, and widening. Clang-derived direct member paths, constant/wildcard array indices, scalar pointer dereferences, supported trivial `new`/`delete`, and lifetime checks now flow through the same symbolic state. Pointer arithmetic, globals/escapes, references, ownership, array/placement allocation, non-trivial object lifetime, and complete C++ memory semantics remain unsupported.

The shared semantic index computes a flow-insensitive points-to view and pairwise alias facts for inspection. The path-sensitive symbolic state separately tracks pointer targets and symbolic memory cells. Only a singleton known target can be read or written as a precise cell. Direct writes to a scalar with a known alias update the corresponding memory cell, preserving coherence between the scalar environment and the heap abstraction.

Unknown, external, or multi-target pointer access is not treated as a harmless no-op. It makes the affected proof path inconclusive. The model does not yet cover pointer arithmetic, arrays, fields, unions, globals, dynamic allocation, references, object lifetime, deallocation, ownership, escape analysis, volatile/atomic memory, or general C++ aliasing rules. The flow-insensitive semantic report is an inventory, not the proof state itself.

## 3. CFG and loops

Clang lowering constructs explicit basic blocks for supported conditionals, `while` loops, and canonical `for` loops. A canonical `for` lowering preserves initialization-before-header, condition-at-header, body, increment, and the back-edge. The semantic index identifies cyclic blocks.

The interval domain uses a worklist and joins over the CFG. The symbolic verifier currently bounds path/depth exploration and does not prove arbitrary cyclic paths. `loop-check` is a separate induction kernel. It accepts a precondition, condition, supplied invariant, transition relation, and exit property, then discharges initiation, preservation, and exit obligations with the SMT solver.

The semantic report now emits unproved candidates for monotone ascending/descending unit-step scalar loops with normalized comparisons and a unique dominating initialization, as documented in `ARCHITECTURE.md`. These are candidate expressions only; they do not prove initiation, preservation, exit, overflow safety, path feasibility, or termination. `loop-check` does not infer invariants from arbitrary source loops. It does not prove termination. Its `--straight-line` switch is a caller assertion that the supplied transition accurately represents one supported loop-body path. `break`, `continue`, `do-while`, range-based `for`, nested-loop summaries, and general branching transitions are not covered by the source symbolic engine.

## 4. Interprocedural analysis

The legacy untyped IR path supports direct same-module summaries for selected acyclic scalar functions. Call-graph construction identifies unresolved calls and recursive strongly connected components. A summary is usable only when its body and effects fit the supported straight-line model.

Typed Clang functions do not consume mathematical-integer summaries. The typed path constructs summaries only for same-module, acyclic, side-effect-free integral scalar callees. Argument conversions, internal assignment conversions, return conversions, and evaluated expressions that may overflow are carried into the caller. Branches, recursive calls, external calls, pointer/memory effects, unsupported statements, and non-integral contracts remain inconclusive. This is intentional: reusing a summary under different arithmetic semantics would make the proof unsound.

## 5. Exceptions, dispatch, and concurrency

The repository contains explicit model kernels for selected control effects, inheritance/dispatch relationships, and concurrent access events. They are not yet extracted comprehensively from Clang source and do not constitute whole-program exception, virtual-dispatch, or data-race analysis. A model result from manually supplied hierarchy/events must be labelled as such.

## 6. Counterexample replay

Replay builds a temporary native harness around the original translation unit, compiles with undefined-behavior instrumentation, invokes the function with a solver model, and evaluates the rule property against the native result. For typed integer parameters, model values are decoded using the original width and signedness, then materialized using the source parameter type. This matters for negative signed values and narrow unsigned parameters.

Replay can corroborate supported scalar counterexamples and may observe undefined behavior under the chosen compiler configuration. It cannot recreate arbitrary heap state, thread schedules, environmental inputs, build flags, or cross-translation-unit link behavior. It is native code execution, not a sandbox. The explicit opt-in flag is an acknowledgement, not isolation.

## 7. Evidence contract

For symbolic findings, retain the rule ID and hash, source hash, normalized IR hash, semantic assumptions, path trace, solver version, SMT query by phase, satisfiability result, model where available, and replay outcome. A report must not discard `INCONCLUSIVE`, unsupported diagnostics, or solver errors when converted to SARIF or another integration format.

`VERIFIED` applies only to the stated property, represented paths, selected source subset, target profile, and listed assumptions. It is not a whole-program correctness or security claim.
