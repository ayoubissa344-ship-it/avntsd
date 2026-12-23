# C++ Memory Semantics: Clang-to-IR-to-SMT

## Purpose

Specifies the path from Clang memory operations through the IR and the abstract heap to SMT queries.

## Scope

Covers local objects, member and array paths, scalar pointer dereference and trivial-type allocation.

## Integration path

The memory pipeline is not a detached points-to demo. The Clang frontend emits typed memory operations into the same function CFG consumed by `IrLoader`, `SymbolicVerifier`, and `AbstractHeap.State`:

```text
C++ AST
  -> HeapAddress / HeapField / HeapIndex / Allocate / Deallocate
  -> IrLoader validation
  -> path-sensitive SymbolicVerifier state
  -> AbstractHeap target/path/lifetime transfer
  -> symbolic value reconstruction
  -> QF_BV property query
```

Every source location is retained on the operation. The IR exchange operations are:

| IR op | Meaning |
|---|---|
| `heap_address` | Establish a root object identity for a named local aggregate or array. |
| `heap_field` | Derive a member path from a known base pointer; union members are marked as overlapping. |
| `heap_index` | Derive a constant-index or wildcard-index path. |
| `heap_load` | Read a scalar expression stored at the derived location. |
| `heap_store` | Store a scalar expression at the derived location. |
| `allocate` | Create one path-local allocation identity for a supported trivial-type `new` expression. |
| `deallocate` | Mark all aliases and derived subobjects of the target as freed. |

## Abstract location model

An abstract location is a root identity and a selector sequence:

\[
\ell = (o, p_1, \ldots, p_n), \quad p_i \in \{Field(f), Index(i), Index(*)\}
\]

Different ordinary fields and different constant indices are disjoint. A wildcard index may overlap every concrete index and therefore cannot justify a precise load. A parent path may overlap a subobject. Union members overlap regardless of their field spelling, and the symbolic verifier keeps such accesses inconclusive because active-member/object-representation rules are not tracked. Unknown roots remain `MAY_ALIAS`.

The frontend marks a field as a union member when Clang's record metadata identifies the base record as a union. If type metadata is unavailable, lowering must not invent a disjointness fact.

## Allocation identity and lifetime

An allocation operation uses a path-local identity only in the bounded acyclic path explorer. A loop/cycle already makes exploration incomplete, so a repeated dynamic execution of one allocation site cannot be used to produce a proof. The general `allocationSite` abstraction remains a summary and cannot justify strong updates.

`AbstractHeap.State` records freed locations. Deallocation preserves pointer identity so aliases and derived member/element pointers can be checked. `delete` is accepted only for a known path-local dynamic allocation root; stack objects, subobjects, summary allocations, unknown pointers, and non-final record types are not accepted as proven-valid delete targets. A subsequent load or store through a freed or maybe-freed pointer makes the result `INCONCLUSIVE`; the analyzer does not silently continue with stale cell values. Unknown deallocation targets widen lifetime uncertainty.

## Supported source slice

The Clang frontend currently lowers:

- direct scalar member reads and writes through a named local aggregate or a named pointer;
- direct array element reads and writes through a named local array or pointer;
- constant indices precisely and symbolic indices as wildcard paths;
- scalar dereference reads and writes through supported named pointers;
- scalar and trivial-record scalar `new` expressions;
- scalar `delete` for built-in scalar allocations or final trivial-lifetime record types whose complete object identity is known;
- alias propagation through the shared AbstractHeap state.

The source-level integration fixture `scripts/smoke-cpp-memory.sh` checks local and nested fields, arrays of records, constant array indices, trivial allocation, direct and aliased use-after-free, double free, wildcard-index uncertainty, union uncertainty, and frontend diagnostics for excluded array allocation, non-trivial lifetimes, pointer arithmetic, references, and exception flow.

## Deliberate exclusions

The current source profile rejects or leaves inconclusive:

- pointer arithmetic, pointer subtraction, pointer-to-pointer casts, integer-pointer casts, and provenance-sensitive operations;
- symbolic pointer offsets beyond wildcard array indexing;
- `new[]`, `delete[]`, placement new, custom allocators, and allocator replacement;
- non-trivial constructors/destructors, non-final record deletion, and user-defined lifetime effects;
- references, `std::span`, iterators, containers, smart pointers, ownership transfer, and RAII unwinding;
- global/static storage, thread-local storage, escaped objects, unknown external writes, and interprocedural heap summaries;
- bit-fields, base-subobject adjustment, virtual bases, flexible array members, and packed/overlapping implementation-specific layouts;
- object representation, unions beyond conservative overlap, `memcpy`/`memmove`, and volatile/atomic memory semantics.

These exclusions are not cosmetic. They require object lifetime, alias, layout, escape, or ABI semantics that the current frontend and SMT encoding do not yet establish. They must not be inferred from syntax alone.

## Soundness conditions

A `VERIFIED` result involving memory is conditional on all of the following:

1. Clang accepted the translation unit under the selected target profile.
2. Every memory operation on the relevant path was lowered to a supported IR operation.
3. Every loaded value was initialized by a modeled store on that path.
4. The target set was precise enough for the transfer used; unknown and multi-target effects are not promoted to strong updates.
5. Every array index used in a proof has an established in-bounds fact. Constant indices are checked against known local-array extents; pointer indices and symbolic indices without range proofs remain inconclusive.
6. Lifetime checks reported `LIVE` for every dereference.
7. The explored path set was complete for the supported CFG subset.
8. The property and every relevant expression were representable in the typed SMT model.

The memory smoke suite is an integration regression, not an independent C++ conformance suite or a proof of full language coverage.
