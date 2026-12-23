# Local Memory in Abstract Interpretation

## Purpose

Defines how the local abstract heap is combined with the scalar interval domain into one product state.

## Scope

Covers the interval analysis in `analysis.Absint` and its heap component. Symbolic execution and cross-translation-unit effects are specified in their own documents.

## State

The ordinary interval-analysis state is now a product domain:

\[
\mathcal{S} = \mathcal{V} \times \mathcal{H}
\]

where \(\mathcal{V}\) maps scalar variables to integer intervals and
\(\mathcal{H}\) is `AbstractHeap.State`, containing pointer targets, abstract
memory cells, unknown writes, freed locations, and lifetime uncertainty.

The product order and join are component-wise:

\[
(v_1,h_1) \sqsubseteq (v_2,h_2)
\iff v_1 \sqsubseteq_V v_2 \land h_1 \sqsubseteq_H h_2
\]

\[
(v_1,h_1) \sqcup (v_2,h_2)
= (v_1 \sqcup_V v_2,\; h_1 \sqcup_H h_2)
\]

Widening is also component-wise, with the heap finite-set threshold fixed at
32 targets/atoms in this integration. This is an implementation parameter,
not a semantic guarantee about program size.

## Transfer functions

- `AddressOf(p, x)` binds `p` to the abstract local object `local:x`.
- `PointerCopy(q, p)` copies the points-to set, preserving aliases.
- `Store(p, e)` evaluates `e` in the scalar domain, encodes its interval as an
  internal tagged atom, and updates the heap through its strong/weak update
  policy.
- `Load(x, p)` reads the abstract cell and decodes all represented interval
  atoms; a top, absent, wildcard, or otherwise imprecise read becomes an
  opaque interval.
- `HeapAddress`, `HeapField`, and `HeapIndex` carry object paths through the
  same state; `HeapLoad` and `HeapStore` use the same cell semantics.
- `Allocate` and `Deallocate` update allocation/lifetime facts. They do not
  establish general C++ ownership or destructor correctness.
- A complete same-module acyclic pointer-effect summary is applied at a call
  site. Reads preserve cells; writes and escapes replace affected cells with
  unknown values; deallocation updates lifetime state. Nested field/index paths
  are reconstructed in the caller heap. An unresolved call, incomplete summary,
  non-variable pointer argument, or malformed path invalidates heap precision.

For a concrete singleton precise target, the heap may perform a strong update.
For a multi-target, summary, wildcard, or unknown target, it retains a weak or
unknown update according to `AbstractHeap.State`. A load that cannot identify
all possible source cells is opaque; it is never silently treated as a known
scalar value.

## Soundness boundary

This product-domain integration proves only that the interval solver carries
the memory facts represented in its IR. It does not make the frontend complete.
Global storage, pointer arithmetic, arbitrary casts, escaped aliases,
concurrent interference, exception unwinding, full C++ lifetime rules, and
interprocedural pointer effects are supported only for complete same-module acyclic summaries; branch-sensitive summaries, recursion, globals, and arbitrary pointer arguments are not modeled. Unsupported
operations must remain diagnostic or opaque, not be interpreted as no-ops.

## Regression evidence

`scripts/smoke-abstract-memory-analysis.sh` checks:

1. a local store/load round trip through a copied pointer alias;
2. joining distinct stored values from two CFG predecessors; and
3. invalidation of a local-memory fact after an unresolved external call; and
4. preservation/invalidation of caller heap facts through complete nested read/write summaries.

These are focused contract checks, not a claim of complete C++ memory safety.
