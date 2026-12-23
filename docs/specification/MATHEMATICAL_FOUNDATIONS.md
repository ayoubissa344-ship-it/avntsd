# Mathematical Foundations

## Purpose

This index is the canonical entry point for the mathematical definitions used by avntSD's analysis and verification engines.

## Scope

The documents specify implemented abstractions and their explicit limits. They are not a claim that every source-language construct or every whole-program memory effect is modeled.

## Specification index

| Domain | Mathematical document | Subject |
|---|---|---|
| Abstract interpretation | [Semantic Mathematics](SEMANTIC_MATHEMATICS.md) | Abstract states, ordering, transfer, and verification outcomes |
| Abstract heap | [Abstract Interpretation Memory](ABSTRACT_INTERPRETATION_MEMORY.md) | Heap locations, paths, joins, and conservative invalidation |
| Local memory | [Abstract Heap](ABSTRACT_HEAP.md) | Field/index-sensitive memory domain and lifetime abstraction |
| Cross-TU memory | [Cross-TU Memory SSA](CROSS_TU_MEMORY_SSA.md) | Build-compatible pointer effects, memory events, and CFG joins |
| Project summaries | [Project Memory Summaries](CROSS_TU_MEMORY_SSA.md) | Build provenance and summary composition |
| Symbol resolution | [Cross-TU Symbol Resolution](CROSS_TU_SYMBOL_RESOLUTION.md) | Canonical symbols, linkage, and ambiguity |
| Alias abstraction | [Alias Analysis Mathematics](ALIAS_ANALYSIS.md) | Implemented finite alias relations and conservative unknown state |
| Symbolic verification | [Symbolic Verification](SYMBOLIC_VERIFICATION.md) | Path constraints, SMT obligations, and bounded proof status |
| Integer semantics | [C++ Integer Semantics](CPP_INTEGER_SEMANTICS.md) | Supported LP64 conversions and bit-vector obligations |

## Notation and authority

For an abstract domain \\(D^\\#\\), write \\(\\sqsubseteq\\) for its information ordering, \\(\\sqcup\\) for join, and \\(\\gamma\\) for concretization. A formula in these documents specifies only the corresponding implemented domain. It does not establish complete C or C++ semantics unless the relevant frontend and transfer coverage explicitly say so.

## Limitations

Global/static whole-program memory SSA, arbitrary pointer provenance, complete alias analysis, full C++ object lifetime, complete virtual/function-pointer dispatch, and the complete C++ concurrency model are not claimed by release 3.0.0.

## Validation

Run `scripts/test-analysis-domain-contracts.sh`, `scripts/smoke-cross-tu-memory-ssa.sh`, `scripts/smoke-abstract-memory-analysis.sh`, `scripts/smoke-symbolic-heap.sh`, and `scripts/smoke-cpp-integral-conversions.sh` for the named implemented contracts.

## References

See [Documentation Standard](../project/DOCUMENTATION_STANDARD.md), [Architecture](../architecture/OVERVIEW.md), and [Language Semantics Coverage](../reference/LANGUAGE_COVERAGE.md).
