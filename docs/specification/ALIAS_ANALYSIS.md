# Alias Analysis Mathematics

## Purpose

This document defines the finite alias information currently represented by avntSD and the conservative behavior used when a source pointer relationship is not represented.

## Scope

The specification covers supported local pointer copies, address-taking, field/index paths, allocation-site identities, and pointer-parameter effects transferred through uniquely resolved direct calls. It does not define a complete C/C++ points-to analysis or global-memory SSA.

## Definitions

Let \(V\) be the finite set of represented pointer-valued IR variables, \(L\) the finite set of abstract locations, and \(P\) the finite set of supported field/index paths. A represented points-to relation is

\[
Pt^\# : V \rightarrow \mathcal{P}(L \times P) \cup \{\top_{ptr}\}.
\]

\(\top_{ptr}\) denotes an unknown target set. It is not the empty set: the empty set means that no represented target is possible, while \(\top_{ptr}\) means the analysis cannot identify the target.

## Specification

The information order is subset inclusion for finite target sets, with every finite set below the unknown element:

\[
A \sqsubseteq B \iff (B=\top_{ptr}) \lor (A\subseteq B).
\]

The join is

\[
A \sqcup B = \begin{cases}
\top_{ptr} & A=\top_{ptr} \lor B=\top_{ptr},\\
A\cup B & \text{otherwise.}
\end{cases}
\]

For a supported pointer copy \(y := x\),

\[
Pt^\#_{out}(y)=Pt^\#_{in}(x),
\]

while other variables retain their prior values unless the transfer explicitly invalidates them. For a supported address expression \(x := \&o.p\), the result is the represented abstract object location paired with path \(p\). Unsupported pointer arithmetic, escaped storage, unresolved external effects, or ambiguous call targets force the affected target to \(\top_{ptr}\) or invalidate the affected heap region.

For a call effect on formal parameter \(p_i\), a concrete supported actual variable \(x_i\) instantiates the effect at the caller's represented abstract location. If the actual expression cannot be mapped to one supported variable/path, no precise alias substitution is permitted; the caller heap is conservatively invalidated for the affected region.

## Limitations

The relation is not a complete inclusion-based or flow-sensitive points-to solution for arbitrary C/C++. It does not establish alias completeness for globals, function pointers, virtual dispatch, pointer-int casts, placement new, unions, custom allocators, dynamic loading, or unmodeled library calls. No claim of global/alias-complete Cross-TU Memory SSA is made.

## Validation

The implementation contracts are exercised by `scripts/smoke-abstract-memory-analysis.sh`, `scripts/smoke-heap-domain.sh`, `scripts/smoke-symbolic-heap.sh`, `scripts/smoke-cross-tu-memory-ssa.sh`, and `scripts/smoke-interprocedural-memory-transfer.sh`. These tests validate named cases, not universal alias soundness.

## References

See [Abstract Heap](ABSTRACT_HEAP.md), [Cross-TU Memory SSA](CROSS_TU_MEMORY_SSA.md), [Project Memory Summaries](CROSS_TU_MEMORY_SSA.md), and [Mathematical Foundations](MATHEMATICAL_FOUNDATIONS.md).
