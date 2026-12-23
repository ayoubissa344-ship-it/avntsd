# Data-flow analysis

## Purpose

The `dataflow` command exposes facts computed over normalized avntSD IR. It is an inspection tool; it does not issue a program-correctness verdict.

```sh
bin/avntsd dataflow path/to/project
bin/avntsd dataflow path/to/module.avir.json
```

For source projects, the command uses the Clang frontend and analyzes its normalized IR. For a supplied IR file, it loads that representation directly.

## Scope

Covers reaching definitions, use-def links and constant propagation over normalized IR.

## Reaching definitions

A forward may-analysis computes `IN[B]` and `OUT[B]` over the CFG:

- `IN[B]` is the union of predecessor `OUT` sets, with parameter definitions at entry.
- `OUT[B] = GEN[B] ∪ (IN[B] − KILL[B])`.
- `KILL` contains definitions of variables written by the function, including definitions in other blocks.

Unsupported statements conservatively invalidate affected definition facts. The analysis is intraprocedural.

## Use-def links

Reads in supported assignment expressions, direct call arguments, branch predicates, and return expressions are connected to definitions that may reach the read. Keys identify a block, statement index, or terminator and the variable being read. Source lines are supplementary because several IR operations may share one line.

## Constant propagation

The flat lattice is `UNDEF < CONSTANT(n) < OVERDEFINED`. Unequal constants merge to `OVERDEFINED`. `UNDEF` represents absence of a reachable value fact; it is not proof that a C++ object is definitely uninitialized. Locals without supported initializers are conservatively treated as overdefined. Arithmetic that cannot be represented safely by the legacy constant evaluator becomes overdefined rather than an invented wrapped constant.

Calls with assigned results become overdefined. Unsupported statements invalidate facts. The worklist has an iteration guard; reaching it is reported as non-convergence rather than an unbounded run.

## Type and memory boundary

The normalized IR now carries optional Clang-derived type metadata, but the classic reaching-definition and constant-propagation passes are not a full memory SSA. The separate `semantic` command reports types, points-to sets, alias relations, memory operations, and cyclic CFG blocks. The typed symbolic verifier has a path-sensitive local-memory model for the narrow documented pointer subset.

Do not interpret a scalar use-def chain as a complete alias-aware dependence graph. Pointer writes, globals, fields, arrays, atomics, volatile accesses, exceptional control-flow edges, and interprocedural side effects are not comprehensively represented by these data-flow passes.

## Convergence and interpretation

The analysis is bounded by an iteration guard. If it reports non-convergence, consumers must not treat the partial facts as complete. No `VERIFIED` or whole-program security claim is emitted by `dataflow`.
