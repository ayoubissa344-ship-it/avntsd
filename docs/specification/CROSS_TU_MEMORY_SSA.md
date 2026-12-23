# Cross-TU Memory SSA: Restricted Mathematical Specification

## Purpose

Specifies cross-translation-unit memory-effect transfer and the memory use/definition graph.

## Scope

Restricted to uniquely resolved direct external calls between translation units with exact build compatibility.

## 1. Scope

This specification defines the Cross-Translation-Unit (Cross-TU) memory-effect transfer currently integrated into avntSD's project analyzer. The implementation admits only uniquely resolved direct calls to externally linked functions in translation units with exact build-identity compatibility. It transfers supported pointer-parameter effects into the caller abstract heap and constructs reaching memory-use/definition chains, including explicit CFG phi versions, for those represented call-effect locations.

This is a restricted interprocedural Memory SSA model. It is not a complete C/C++ memory model, global alias analysis, whole-program memory SSA or a full C++ ABI/ODR model. In particular, the SSA graph is limited to memory locations introduced by admitted cross-TU pointer-parameter effects; it does not rename every source-level load/store.

## 2. Translation-unit admission

For a translation unit \(u\), define build provenance

\[
B(u)=(L_u,S_u,A_u,F_u,C_u,V_u,H_u),
\]

where \(L\) is language, \(S\) language standard, \(A\) target ABI, \(F\) the normalized compile-configuration fingerprint, \(C\) compiler identity, \(V\) compiler version and \(H\) source content hash.

Cross-TU composition is admitted only when every component is present and the compatibility fields match exactly:

\[
u\sim_B v \iff B(u),B(v)\text{ are complete and }(L,S,A,F,C,V)_u=(L,S,A,F,C,V)_v.
\]

The source hashes identify the two input contents; they are not required to be equal. Missing metadata is `INDETERMINATE`; a known mismatch is `INCOMPATIBLE`.

## 3. Function resolution

Let \(\sigma(f)\) be the frontend's canonical function symbol and \(\lambda(f)\) its linkage. A target is eligible only if:

\[
External(f)\land UniqueDefinition(\sigma(f))\land DirectCallTargetKnown.
\]

Display-name equality is not a substitute for canonical symbol identity. Internal-linkage symbols remain translation-unit local.

## 4. Pointer effect summaries

For a supported callee \(g\), a summary is a finite set

\[
M(g)\subseteq P_g\times Path\times K,
\]

where \(P_g\) is the set of pointer formals, \(Path\) is the represented member/index path domain, and

\[
K=\{READ,WRITE,DEALLOCATE,ESCAPE,UNKNOWN\}.
\]

A write may additionally carry a constant value \(c\in\mathbb Z\), written \((p,\pi,WRITE,c)\). The summary has a completeness bit. Incomplete summaries do not authorize a precise memory transfer; they cause abstract-heap invalidation.

For a call \(f\to g\), if formal \(p_i\) maps to caller variable \(x_i\), a callee effect on \((p_i,\pi)\) is instantiated at the abstract caller location

\[
\ell=(id(f),x_i,\pi).
\]

This identity is local to the caller function and is not a claim that all variables with the same spelling in the program denote the same object.

## 5. Memory-event sequence

Each admitted call effect becomes an event

\[
e=(id, f, b, i, \ell, k),
\]

where \(b\) is the caller CFG block and \(i\) the statement index. `READ` is a use. `WRITE`, `DEALLOCATE`, `ESCAPE` and `UNKNOWN` are definitions or conservative invalidations.

Let \(Def(b,\ell)\) be the ordered definitions for location \(\ell\) in block \(b\), and let \(lastDef(b,\ell)\) be its final event when nonempty. The entry version is \(v_0(\ell)\).

## 6. Reaching memory versions and CFG phi nodes

For each caller function and tracked location, the implementation computes finite reaching-definition sets over the CFG. At the entry block:

\[
RD_{in}(entry,\ell)=\{v_0(\ell)\}\cup\bigcup_{p\in Pred(entry)}RD_{out}(p,\ell).
\]

For any other block:

\[
RD_{in}(b,\ell)=\bigcup_{p\in Pred(b)}RD_{out}(p,\ell).
\]

Define the normalized join value

\[
J(B,b,\ell)=
\begin{cases}
\{v_\phi(b,\ell)\},&|B|>1,\\
B,&|B|\le 1.
\end{cases}
\]

The block transfer is

\[
RD_{out}(b,\ell)=
\begin{cases}
\{id(lastDef(b,\ell))\},&Def(b,\ell)\ne\varnothing,\\
J(RD_{in}(b,\ell),b,\ell),&Def(b,\ell)=\varnothing.
\end{cases}
\]

The finite equations are iterated to a fixed point over stable version identifiers. A phi version is propagated as one reaching version to successor blocks; the incoming set is not repeatedly expanded after the join. If the deterministic iteration bound is exceeded, a `memory-ssa-diagnostic` is emitted with status `INCONCLUSIVE`.

At a block where \(|RD_{in}(b,\ell)|>1\), the graph creates the stable memory-phi version:

\[
v_\phi(b,\ell)=\phi(RD_{in}(b,\ell)).
\]

Every incoming version is linked to that phi node with a `PHI_INPUT` edge. A `READ` event consumes the current version after join normalization; a definition creates a fresh version linked to its previous version. This supplies explicit memory joins for the tracked call-effect locations, including supported loop backedges.
## 7. Abstract-heap transfer

The graph is the evidence representation of the same call summaries used by the interval analyzer. A constant `WRITE` effect stores the encoded constant into the represented abstract-heap path. A `READ` leaves memory unchanged. `DEALLOCATE` updates lifetime state. `ESCAPE` and `UNKNOWN` invalidate the affected abstract memory. Incomplete summaries, non-variable actual pointer arguments and multiple mutating formals mapped to the same actual variable fail closed by invalidating heap precision.

The CFG phi graph does not itself refine the interval values. The abstract heap computes its own CFG join. A `VERIFIED` result remains conditional on that value-domain transfer and the represented source subset.

## 8. Soundness boundary

The intended over-approximation applies only to the represented pointer-parameter effects, only when the AVIR preserves the source operations, and only under the exact build-identity and call-resolution gates above. The following are not yet fully modeled:

- externally linked global objects and cross-TU global read/write effects;
- arbitrary alias sets, pointer arithmetic and pointer provenance;
- indirect calls, function pointers, virtual dispatch, dynamic interposition and plugin-loaded symbols;
- full C++ ODR, COMDAT/weak definitions, templates, inline header definitions and module semantics;
- source-derived exception unwinding and the C/C++ concurrency memory model;
- all source-level loads/stores as a single whole-program memory SSA graph.

Therefore the report label `INTEGRATED_CROSS_TU_POINTER_EFFECTS` means the restricted pointer-effect transfer and its evidence graph were integrated. It does not mean complete Cross-TU Memory SSA for all program memory.
