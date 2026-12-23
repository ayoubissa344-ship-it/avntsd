# Semantic Mathematics and Verification Foundations

## Purpose

Specifies the mathematical models behind the implemented analyses.

## Scope

Covers intervals, fixpoints, abstract memory, loop obligations, integer ranges, bit-vectors and SMT proof queries.

## 1. Purpose and interpretation

This document specifies the mathematical models used by avntSD's implemented analysis components. It is intended to make the assumptions, domains, transfer functions, and proof obligations reviewable independently of the Java implementation.

A mathematical definition in this document is not, by itself, evidence that every corresponding C++ construct is extracted from source. The Clang frontend lowers a restricted source subset: direct local member paths, constant/wildcard array indices, scalar pointer dereferences, trivial-type allocation, and deallocation lifetime checks are connected to the field-sensitive abstract heap. Pointer arithmetic, globals/escapes, ownership, non-trivial object lifetime, and general C++ memory semantics remain outside that integration. The non-relational interval analyzer and the typed bit-vector symbolic path are distinct engines with different integer semantics.

The terms **sound within the modeled fragment** and **verified** are always conditional on faithful lowering, the selected target profile, the supported expression grammar, solver completion, and the stated assumptions. No claim of whole-language C++ soundness is made.

## 2. Concrete program model

Let a normalized function be represented by a control-flow graph:

\[
G=(N,E,n_0,N_R)
\]

where \(N\) is the set of basic blocks, \(E\subseteq N\times N\) is the successor relation, \(n_0\) is the entry block, and \(N_R\) is the set of return blocks.

A concrete machine state is abstractly written as:

\[
\sigma=(\rho,\mu,\kappa)
\]

where:

- \(\rho\) maps source variables to concrete scalar values;
- \(\mu\) maps concrete memory locations to stored values;
- \(\kappa\) contains the remaining execution context relevant to the modeled fragment.

For a statement \(s\), its concrete transition relation is:

\[
\llbracket s\rrbracket\subseteq\Sigma\times\Sigma.
\]

For deterministic supported scalar assignments this relation is usually a partial function. It is not defined here for arbitrary C++ statements, undefined behavior, data races, exceptions, or unsupported object-lifetime operations.

## 3. Abstract interpretation

### 3.1 Abstraction and concretization

An abstract domain \(A\) is ordered by \(\sqsubseteq\), with join \(\sqcup\), bottom \(\bot\), and top \(\top\). Its abstraction and concretization functions are:

\[
\alpha: \mathcal P(\Sigma)\rightarrow A,
\qquad
\gamma:A\rightarrow\mathcal P(\Sigma).
\]

The intended safety condition for an abstract transfer function \(F^\#\) is:

\[
\alpha(F(S))\sqsubseteq F^\#(\alpha(S))
\]

for every concrete state set \(S\) represented by the modeled fragment. This is the local transfer-function condition. It does not establish that the frontend's lowering is faithful or that omitted language constructs are covered.

### 3.2 Non-relational interval domain

For one integer variable, an interval is:

\[
I=[l,u],\qquad l\leq u,
\]

with symbolic bounds \(-\infty\) and \(+\infty\). The concretization is:

\[
\gamma_I([l,u])=\{x\in\mathbb Z\mid l\leq x\leq u\}.
\]

The implementation also carries an `opaque` bit. It records that a value may depend on an uninitialized read, unresolved call, or unsupported effect. It is provenance/uncertainty metadata, not an additional numeric bound.

The interval join is the least interval containing both operands:

\[
[l_1,u_1]\sqcup[l_2,u_2]
=[\min(l_1,l_2),\max(u_1,u_2)].
\]

The meet is intersection:

\[
[l_1,u_1]\sqcap[l_2,u_2]
=[\max(l_1,l_2),\min(u_1,u_2)],
\]

and is empty when the lower endpoint exceeds the upper endpoint.

For finite endpoints, the implemented arithmetic abstractions are:

\[
[l_1,u_1]+[l_2,u_2]
=[l_1+l_2,u_1+u_2],
\]

\[
[l_1,u_1]-[l_2,u_2]
=[l_1-u_2,u_1-l_2],
\]

\[
[l_1,u_1]\times[l_2,u_2]
=[\min P,\max P],
\]

where

\[
P=\{l_1l_2,l_1u_2,u_1l_2,u_1u_2\}.
\]

The implementation uses saturating symbolic infinities for endpoint arithmetic. This interval engine interprets arithmetic over mathematical integers; it does **not** model C++ fixed-width overflow. Fixed-width semantics belong to the separate typed symbolic path in Section 7.

### 3.3 Abstract states

For a finite variable set \(V\), a non-bottom abstract state is a mapping:

\[
S^\#:V\rightarrow I.
\]

An absent variable binding is read as an opaque top interval, representing the possibility that the variable has no known initialized value on the current path. The state join is pointwise:

\[
(S_1^\#\sqcup S_2^\#)(x)
=S_1^\#(x)\sqcup S_2^\#(x).
\]

The distinguished state \(\bot\) represents an unreachable program point and is the identity of join.

### 3.4 Three-valued conditions and refinement

A condition is evaluated in a three-valued domain:

\[
\mathbb B^\#=\{\mathbf T,\mathbf F,\mathbf M\},
\]

where \(\mathbf M\) means that both truth values remain possible. For interval comparison, for example:

\[
[l_1,u_1]<[l_2,u_2]=\begin{cases}
\mathbf T & u_1<l_2,\\
\mathbf F & l_1\geq u_2,\\
\mathbf M & \text{otherwise.}
\end{cases}
\]

When a branch assumes \(x<c\), the interval is intersected with the feasible region:

\[
[l,u]\leftarrow[l,u]\sqcap[-\infty,c-1].
\]

For \(x\leq c\), the upper bound becomes \(c\); for \(x>c\), the lower bound becomes \(c+1\); for \(x\geq c\), the lower bound becomes \(c\). Equality intersects the two operand intervals. These refinements are non-relational: they do not preserve arbitrary relations such as \(x=y+1\) after the values cease to be singletons.

### 3.5 CFG equations and fixpoints

For each block \(n\), let \(IN(n)\) and \(OUT(n)\) be its abstract input and output states. The forward data-flow equations are:

\[
IN(n)=\bigsqcup_{p\in pred(n)}OUT(p),
\]

\[
OUT(n)=F_n^\#(IN(n)),
\]

where \(F_n^\#\) is the composition of the block's abstract statement transfers and terminator refinements.

A solution is a fixpoint of these equations. Since interval bounds can expand indefinitely along loops, the implementation applies widening after a small number of visits. For intervals, widening is:

\[
[l,u]\nabla[l',u']
=
[\;l'<l? -\infty:l,\quad u'>u?+\infty:u\;].
\]

This forces moving bounds to infinity and stabilizes the interval component. Widening sacrifices precision to obtain convergence; it is not a proof that the resulting interval is exact.

## 4. Abstract heap and alias domain

### 4.1 Abstract locations

An abstract location is an object identity followed by a finite selector path:

\[
\ell=(o,s_1,\ldots,s_n).
\]

Selectors currently defined by the heap kernel are:

\[
s ::= Field(f)\mid UnionField(f)\mid Index(i)\mid Index(*) .
\]

`Index(*)` denotes an unknown index. The object identity \(o\) is a local-object identity, an allocation-site summary identity, or the distinguished unknown identity. An allocation-site identity may summarize multiple concrete allocations produced by the same site; it must not be confused with a unique runtime allocation. The implementation marks such locations with a summary bit. A local object identity is exact within one modeled function activation; an allocation-site identity is not.

### 4.2 Exact identities versus summary identities

Let `summary(ℓ)` indicate that an abstract location represents more than one possible concrete object. The constructors have the following intended meanings:

\[
summary(Local(x))=false,\qquad summary(AllocSite(a))=true.
\]

Even when a points-to set is a singleton, a summary location is not necessarily one concrete object. Therefore the strong-update condition is:

\[
Strong(P) \iff P=\{\ell\} \land \neg summary(\ell).
\]

A singleton allocation-site target uses a weak update. Likewise, two identical paths rooted at the same allocation-site summary are `MAY_ALIAS`, not `MUST_ALIAS`, because separate executions of the allocation statement may have produced distinct objects. This distinction prevents a finite abstract identity from being mistaken for a concrete allocation identity.

### 4.3 Points-to sets

The target domain is:

\[
Pts^\#=\mathcal P_{fin}(Loc)\cup\{\top_L\}.
\]

Finite elements are ordered by subset inclusion. Every finite element is below \(\top_L\). The empty set means no possible target; \(\top_L\) means an unknown target. These meanings are intentionally different.

The join is:

\[
P\sqcup Q=\begin{cases}
\top_L & P=\top_L\lor Q=\top_L,\\
P\cup Q & \text{otherwise.}
\end{cases}
\]

### 4.4 Path overlap and alias classification

The heap classifier returns `MUST_ALIAS`, `NO_ALIAS`, or `MAY_ALIAS`.

For singleton finite target sets, the relation is determined by their locations. For finite sets \(P,Q\):

\[
Alias(P,Q)=\begin{cases}
MAY & P=\top_L\lor Q=\top_L,\\
NO & P=\varnothing\lor Q=\varnothing,\\
MUST & P=Q=\{\ell\}\land\neg summary(\ell),\\
NO & \forall p\in P,\forall q\in Q:\ Alias(p,q)=NO,\\
MAY & \text{otherwise.}
\end{cases}
\]

At the location level, distinct established object roots are disjoint. For a shared root, the first differing ordinary field or distinct constant index establishes disjointness. Union members, wildcard indices, unknown roots, and prefix paths remain potentially overlapping. A path prefix is conservative because an aggregate object and one of its subobjects may refer to overlapping storage.

### 4.5 Heap values and memory state

The implemented heap kernel stores abstract value sets in cells. Its abstract state is:

\[
H^\#=(Pts^\#,Mem^\#,W^\#),
\]

where \(Pts^\#\) maps pointer names to target sets, \(Mem^\#\) maps abstract locations to value abstractions, and \(W^\#\) is a summary of writes whose targets are unknown.

A missing pointer binding is interpreted as \(\top_L\). A missing cell read yields top when no known value can be established. This prevents absence of a fact from being mistaken for a null pointer or a known zero value.

### 4.6 Store semantics

For a store through pointer \(p\) with value \(v\), let \(P=Pts(p)\). For a finite target set, the update to each cell \(m\) is:

\[
Mem'(m)=\begin{cases}
v & P=\{m\}\land\neg summary(m),\\
Mem(m)\sqcup v & m\in P\land (|P|>1\lor summary(m)),\\
Mem(m) & \text{otherwise.}
\end{cases}
\]

The first case is a strong update: the one target is an exact object identity. The second case is weak: either several targets are possible or the singleton target summarizes multiple runtime objects. For an unknown target:

\[
Pts(p)=\top_L\Rightarrow W:=W\sqcup v.
\]

The unknown-write summary is included in later loads because an unknown write may have modified any queried cell.

### 4.7 Load semantics

For a finite target set, a load joins every cell whose abstract location may overlap a target, together with the unknown-write summary:

\[
Load(p)=W\sqcup
\bigsqcup_{\substack{\ell\in Pts(p)\\m\in dom(Mem)\\Alias(\ell,m)\ne NO}}
Mem(m).
\]

For \(Pts(p)=\top_L\), all known cells are candidates. If no concrete cell value is observed, the result is top. This is conservative but can lose substantial precision.

### 4.8 Heap widening

Finite target and value sets are joined. If a configured positive cardinality threshold is exceeded, the corresponding component is replaced by top:

\[
Widen_K(X,Y)=\begin{cases}
\top & |X\cup Y|>K,\\
X\cup Y & \text{otherwise.}
\end{cases}
\]

This bounds the representation size of each finite-set component. It does not establish termination of every future heap-aware path-sensitive solver.

## 5. Loop invariants as proof obligations

For a loop with precondition \(P\), transition relation \(T(x,x')\), guard \(G(x)\), and candidate invariant \(I(x)\), the standard inductive proof obligations are:

**Initiation**

\[
P(x)\Rightarrow I(x).
\]

**Preservation**

\[
I(x)\land G(x)\land T(x,x')\Rightarrow I(x').
\]

**Exit consequence**

\[
I(x)\land\neg G(x)\Rightarrow Q(x),
\]

where \(Q\) is the desired postcondition.

All three obligations must be discharged for the invariant to establish \(Q\). Proving only initiation or only preservation is insufficient. avntSD's loop-check component checks supplied scalar obligations; the semantic frontend emits unproved candidates only for monotone unit-step scalar loops with a single conditional header and dominating initialization; it does not infer arbitrary loop invariants from C++ loop bodies, and the symbolic path verifier does not summarize general cyclic paths.

## 6. Integer type ranges and conversions

For an integer type \(T\) with width \(w\):

For unsigned types:

\[
min(T)=0,\qquad max(T)=2^w-1.
\]

For signed two's-complement types:

\[
min(T)=-2^{w-1},\qquad max(T)=2^{w-1}-1.
\]

The mathematical modulus is:

\[
M_T=2^w.
\]

The LP64 profile currently used by the typed source path fixes the widths and selected signedness assumptions documented in `CLANG_FRONTEND.md`. The frontend rejects a compiler target that fails its ABI probe rather than silently applying incompatible widths.

Integral promotions first map lower-rank integer types to `int` when `int` represents their entire range; otherwise they map to `unsigned int`. Usual arithmetic conversions then select a common operation type according to rank, signedness, and representable ranges. The implementation covers a documented standard-integer subset, not every C++ conversion rule or every literal form.

## 7. Fixed-width bit-vector semantics

### 7.1 Bit-vector representation

A bit-vector of width \(w\) is an element of:

\[
BV_w=\{0,1,\ldots,2^w-1\}.
\]

Bit-vector addition is modular:

\[
a\oplus_w b=(a+b)\bmod 2^w.
\]

For unsigned values, this modular result is the language-level arithmetic result. For signed C++ addition and subtraction, an out-of-range mathematical result is signed-overflow undefined behavior, not a defined wraparound result.

### 7.2 Signed interpretation

The signed interpretation function is:

\[
S_w(b)=\begin{cases}
b & 0\leq b<2^{w-1},\\
b-2^w & 2^{w-1}\leq b<2^w.
\end{cases}
\]

The unsigned interpretation is simply \(U_w(b)=b\).

### 7.3 Overflow predicates

For signed addition, let \(r=a\oplus_w b\). Overflow occurs exactly when the operands have equal sign bits and the result sign differs:

\[
OV_{s+}(a,b)=
(sign(a)=sign(b))\land(sign(r)\ne sign(a)).
\]

For signed subtraction:

\[
OV_{s-}(a,b)=
(sign(a)\ne sign(b))\land(sign(r)\ne sign(a)).
\]

For unsigned addition:

\[
OV_{u+}(a,b)\iff r<a.
\]

For unsigned subtraction, underflow occurs when:

\[
OV_{u-}(a,b)\iff a<b.
\]

These are the predicates encoded by the fixed-width bit-vector helpers for the supported operations. Their correctness assumes operands have already been converted to the operation type.

### 7.4 SMT obligations

A safety property \(P\) is checked by asking the solver whether its negation is satisfiable under the path constraints \(C\):

\[
C\land\neg P.
\]

- `UNSAT` means no counterexample exists within the encoded path constraints and modeled semantics.
- `SAT` supplies a model that may witness a violation and can be converted into counterexample evidence.
- `UNKNOWN`, timeout, unsupported semantics, or incomplete exploration must not be reported as proof.

For signed arithmetic, a defined-behavior obligation additionally excludes overflow:

\[
C\land OV_s.
\]

The exact query composition depends on the property and the operation being checked. The solver's answer is only as faithful as the expression encoding and source-to-IR lowering.

## 8. Symbolic path verification

For a path with statements \(s_1,\ldots,s_n\), symbolic execution constructs a sequence of symbolic states:

\[
\Phi_0\xrightarrow{s_1}\Phi_1\xrightarrow{s_2}\cdots\xrightarrow{s_n}\Phi_n.
\]

A branch adds its condition or negation to the path constraint. A property is refuted when the accumulated path constraints and the negated property are satisfiable:

\[
\Phi_n\land\neg P.
\]

The current typed engine uses bit-vector semantics for its supported typed integer path. Legacy untyped IR follows a separate mathematical-integer path and must not be interpreted as exact C++ machine arithmetic. Cyclic paths, unsupported statements, incomplete calls, and unsupported memory effects remain outside the proof boundary or produce inconclusive outcomes.

## 9. Evidence and result semantics

The analysis result categories must not be conflated:

- **VERIFIED**: the selected property was proved for the represented paths and explicit assumptions; this is not whole-program certification.
- **VIOLATION / established finding**: a supported analysis established a counterexample or rule violation under its model.
- **POTENTIAL**: evidence indicates a possible issue, but the available model does not establish it conclusively.
- **INCONCLUSIVE**: required semantics, paths, solver outcomes, or environmental facts are missing or unsupported.

A conservative unknown is not a clean result. An unsupported construct must not be silently removed from the proof path and then treated as safe.

## 10. Implementation correspondence

| Mathematical component | Implementation | Current source integration |
|---|---|---|
| Interval domain and interval operations | `analysis/Interval.java` | Used by the IR interval analyzer; mathematical-integer arithmetic only. |
| Abstract variable state and join/widen | `analysis/AbsState.java` | Used by the interval worklist analysis. |
| CFG interval transfer and branch refinement | `analysis/Absint.java` | Supported normalized IR subset. |
| Integer ranges, promotions, conversions | `analysis/CppIntegerModel.java` | C++20 integral conversion, promotions, and usual arithmetic conversions for the selected LP64 profile; broader type conversions remain incomplete. |
| Bit-vector overflow predicates | `analysis/BitVectorVerification.java` | Supported typed arithmetic operations. |
| Abstract locations, points-to sets, heap state | `semantic/AbstractHeap.java` | Domain kernel and contract tests; Clang-derived local member/array/trivial-allocation operations and lifetime checks use the state in symbolic execution; broader C++ memory effects remain excluded. |
| Loop initiation/preservation/exit obligations | `analysis/LoopInvariantVerifier.java` | Supplied obligations; no general automatic invariant inference. |
| SMT path checking | `symbolic/SymbolicVerifier.java`, `symbolic/SmtLib.java` | Bounded supported paths; not a complete C++ semantics engine. |

## 11. Explicit limits and future proof obligations

The following are not established by the mathematics in this document and remain implementation work:

1. Faithful Clang lowering of fields, arrays, unions, allocation/deallocation, pointer arithmetic, references, and object lifetime into the abstract heap.
2. A source-connected, path-sensitive heap state with verified transfer functions for every newly supported memory operation.
3. General C++ integer conversions, floating-point semantics, all operators, templates, overload resolution, and the complete C++ abstract machine.
4. Automatic invariant synthesis with sound initiation, preservation, and exit checks over source-derived loop transitions.
5. Complete interprocedural side-effect, recursion, exception, virtual-dispatch, and concurrency semantics.
6. Independent validation against externally labelled vulnerability corpora and compiler/target configurations.

Until those obligations are implemented and independently evaluated, reports must retain the current partial-coverage and inconclusive boundaries.

## 12. Reproducibility and review

The mathematical definitions should be reviewed together with their implementation and executable contracts. Relevant checks include:

```sh
scripts/build.sh
scripts/smoke-heap-domain.sh
scripts/smoke-semantic-core.sh
scripts/benchmark.sh
```

These checks are engineering regression evidence. They do not establish formal verification of the implementation, full language soundness, or production suitability by themselves.
