# Abstract Heap Domain

## Purpose

Specifies the field-sensitive abstract heap domain shared by symbolic verification and interval analysis: locations, aliasing, lifetime, update rules, join and widening.

## Scope

Covers `com.avntsd.semantic.AbstractHeap` and its integration points. Pointer arithmetic, globals, ownership, non-trivial object lifetime and general C++ memory semantics are excluded.

## Status and scope

`com.avntsd.semantic.AbstractHeap` is a field-sensitive finite-path heap abstraction shared by the source-level symbolic path and the ordinary interval-analysis state. In the interval path it is the memory component of the product domain described in [`ABSTRACT_INTERPRETATION_MEMORY.md`](ABSTRACT_INTERPRETATION_MEMORY.md). Clang lowers a documented subset of local aggregate/member operations, array subscripts, scalar pointer dereferences, trivial-type allocation, and scalar deallocation into typed IR. `SymbolicVerifier` carries the immutable heap state through path exploration. `AbsState` carries it beside scalar intervals through the standard CFG worklist, joins, and widening. Both paths use the same alias, field/index, and lifetime domain, while their scalar value encodings remain analysis-specific.

The integrated path is deliberately partial. It does not model pointer arithmetic, global or escaped storage, references, ownership transfer, placement/array allocation, custom allocators, non-trivial constructors/destructors, or the full C++ object model. Unknown and may-alias accesses, uninitialized loads, freed pointers, and unsupported effects remain `INCONCLUSIVE`.

## Concrete and abstract locations

A concrete memory location is abstracted as an object identity followed by a path:

\[
\ell = (o, s_1, s_2, \ldots, s_n)
\]

where each selector is one of:

- `Field(name)`: an ordinary member;
- `UnionField(name)`: a member whose storage may overlap another union member;
- `Index(i)`: a known array index;
- `Index(*)`: an unknown array index.

Object identities include local objects, allocation-site summaries, path-local allocation instances, and unknown locations. Allocation-site identity is a summary: distinct runtime allocations from the same site may map to one abstract object and therefore cannot justify strong updates. A path-local allocation instance is used only by the bounded acyclic path explorer; cyclic paths are incomplete and cannot yield a proof. Views of subobjects share the same root and differ by path selectors.

The distinguished unknown location is top, written \(\top_L\). It is not an empty points-to set. The empty set denotes no possible target; top denotes an unknown target.

## Alias relation

For two abstract locations \(\ell_1\) and \(\ell_2\), the classifier returns one of three relations:

- `MUST_ALIAS`: both paths identify the same abstract location;
- `NO_ALIAS`: their object identities differ, or a corresponding ordinary field / constant-index selector is disjoint;
- `MAY_ALIAS`: either location is unknown, one path is a prefix of the other, an index is wildcarded, or union storage may overlap.

For finite points-to sets \(P\) and \(Q\):

\[
Alias(P,Q)=
\begin{cases}
MAY & P=\top \lor Q=\top \\
MUST & P=\{\ell\}, Q=\{\ell\} \\
NO & \forall p\in P, q\in Q: Alias(p,q)=NO \\
MAY & \text{otherwise}
\end{cases}
\]

This definition prevents a single disjoint candidate pair from incorrectly proving two multi-target pointers disjoint.

## Lattice

The finite location domain is a powerset with top:

\[
D_L = \mathcal{P}_{fin}(Loc) \cup \{\top_L\}
\]

The order is subset inclusion for finite elements, and every finite element is below top. Join is union, with top absorbing:

\[
A \sqcup B =
\begin{cases}
\top_L & A=\top_L \lor B=\top_L \\
A\cup B & \text{otherwise}
\end{cases}
\]

The value domain uses the same construction over symbolic value atoms. A missing pointer binding is interpreted as top. A missing memory cell means that no known write is available; loading it returns top rather than an invented value.

## Transfer functions

### Pointer assignment

`p = &x` sets the points-to set of `p` to the singleton location of `x`. `q = p` copies the abstract target set. A source pointer that is not tracked yields top.

### Store

For a store `*p = v`:

- if \(Pts(p)=\{\ell\}\), the cell at \(\ell\) is strongly updated;
- if \(Pts(p)\) contains multiple finite locations, each candidate cell is weakly updated by join;
- if \(Pts(p)=\top_L\), the value is added to the unknown-write summary, which is visible to every later load.

A strong update is permitted only for one known abstract target. This condition is essential: updating several possible targets strongly would discard executions in which a different target was selected.

### Load

A load joins values from every cell whose location may overlap a candidate target, plus the unknown-write summary. An unknown pointer load joins all known cells. If no concrete value is known, the result is top.

### Lifetime

The state records freed object identities without erasing pointer bindings. This preserves alias evidence after deallocation. A pointer is classified as `LIVE`, `FREED`, `MAYBE_FREED`, or `UNKNOWN`; a derived field/element pointer inherits the lifetime of its parent object through path overlap. A load or store through any non-live pointer is not used to establish a proof.

### CFG join

State join is component-wise. Freed-object sets are unioned, and unknown lifetime effects propagate to the joined state. If a pointer binding or cell exists on only one incoming path, the merged fact becomes top because the other path provides no compatible information. This is conservative and avoids treating path absence as proof of non-aliasing or uninitialized-state safety.

### Widening

Finite sets can grow as a fixpoint solver visits more paths. Widening joins the states and maps any set whose cardinality exceeds a configured positive threshold to top. This guarantees bounded representation size for this finite-set component; it does not by itself prove termination of every surrounding analysis implementation.

## Executable contracts

`src/test/java/com/avntsd/semantic/AbstractHeapContract.java` checks:

- reflexive must-alias and disjoint ordinary fields;
- disjoint constant indices and wildcard-index uncertainty;
- prefix-path and union overlap;
- unknown locations never becoming `NO_ALIAS`;
- strong and weak update behavior;
- unknown writes affecting later reads;
- join commutativity, idempotence, associativity, and upper-bound behavior;
- conservative treatment of facts missing on one path;
- finite-set widening to top.

Run the domain and product-integration contracts with:

```sh
scripts/smoke-heap-domain.sh
scripts/smoke-abstract-memory-analysis.sh
```

These are domain-level contracts, not a claim that the C++ frontend currently extracts all corresponding source constructs.

## Remaining frontend integration

The direct local field, array-index, trivial-allocation, and scalar-lifetime path is integrated and covered by `scripts/smoke-cpp-memory.sh`. Remaining work includes pointer arithmetic and provenance, global/escaped storage, reference and ownership semantics, allocator families, non-trivial object lifetime and destructor effects, full union/object-representation semantics, and interprocedural heap summaries. The current integration must not be represented as complete C++ heap coverage.
