# Concurrency, Exceptions, Dispatch, and Calls

## Purpose

States the implemented boundary for concurrency, exception, dispatch and call modelling.

## Scope

Covers the Clang coverage audit and the model kernels. Source-derived semantics for these constructs are not provided.

## Current implementation boundary

The Clang frontend now performs a source-derived, fail-closed coverage audit before lowering each function. Functions containing Clang AST exception nodes (`try`, `catch`, `throw`) are excluded with diagnostic `C013`. Functions containing recognized thread, synchronization, atomic, or POSIX-thread types/operations are excluded with diagnostic `C014`. Unrelated supported functions in the same translation unit may still be lowered. These diagnostics mean **not analyzed**, not safe and not vulnerable. The audit is deliberately conservative and is not a substitute for semantic extraction; constructs hidden behind custom wrappers, macros with unusual AST shapes, unresolved aliases, or unrecognized synchronization APIs may still require manual review.

The repository contains reusable kernels for event-level race screening, exception routing, closed-world virtual dispatch, and interprocedural call-graph analysis. These kernels are not a complete source-to-proof pipeline. Clang does not yet extract all relevant operations, and the symbolic verifier does not yet model the complete C++ abstract machine for these domains.

## Concurrency

`ConcurrencyModel` now has two levels. The legacy event comparison checks conflicts and explicit locksets. The ordered trace kernel adds immutable vector clocks and a `TraceBuilder` for thread spawn/join, mutex release/acquire, and a simplified single-atomic-object release/acquire reads-from edge. It distinguishes definite overlap from unknown-target overlap and does not treat unrelated relaxed events as synchronization. Atomic/atomic pairs are excluded from ordinary data-race findings, but this is not a proof of atomic-order correctness.

The trace kernel still does not derive events from Clang source. It does not model fences, `memory_order_consume` dependency chains, condition variables, semaphores, barriers, `call_once`, shared/weak ownership synchronization, all atomic modification orders, sequentially consistent global order across objects, or the complete C++ happens-before relation. The simplified atomic edge assumes the supplied release event is the reads-from source; it is not a general execution-graph enumerator.

Consequently, source code using `std::thread`, pthreads, mutexes, atomics, `volatile`, or custom synchronization must not receive a clean concurrency verdict from this kernel alone. Such constructs remain outside the current source proof profile.

## Exceptions

`CxxControlEffects` provides a hierarchy-aware routing kernel for explicit handler metadata. It does not yet lower `try`, `catch`, `throw`, rethrow, destructor unwinding, exception specifications, `noexcept`, or terminate behavior into the source CFG. A function containing exception control flow is not eligible for a proof that assumes the exceptional path does not exist.

## Virtual dispatch

The hierarchy kernel can compute a closed-world target set only when the supplied class hierarchy is complete and internally consistent. Its explicit contract tests cover base/derived override resolution, open-world incompleteness, first-match catch routing, catch-all handling, unknown dynamic types, and invalid inheritance cycles. Open-world plugins, shared-library boundaries, reflection-like factories, function pointers, callbacks, and unresolved dynamic types invalidate completeness. The source frontend does not yet establish a whole-program closed world for general C++ dispatch.

## Interprocedural analysis

The call graph identifies direct edges, recursive components, and unresolved calls. Typed scalar return summaries remain restricted to same-module, acyclic, side-effect-free functions with supported parameter and return types. A separate `InterproceduralMemoryEffects` pass tracks pointer-parameter read/write/deallocation/escape may-effects across nested acyclic calls. Complete summaries are consumed by the interval heap transfer; incomplete summaries are never treated as empty or pure. Exceptions, recursion, indirect calls, virtual dispatch, and concurrency are not summarized as if they were pure scalar functions.

## Required integration before production concurrency/exception claims

The source audit is a safety boundary only. It does not close the engineering gap. Remaining work is:

1. Replace the coverage gate with source-derived exceptional CFG edges and typed handler metadata for thread lifecycle, synchronization, atomic operations, and memory accesses.
2. Extract source-derived IR events for thread lifecycle, synchronization, atomic operations, and memory accesses, then construct a sound happens-before graph, including release/acquire and fence rules for the selected C++ standard.
3. Track locksets and thread ownership with interprocedural effect summaries.
4. Model destructor unwinding, exception specifications, `noexcept`, termination, and rethrow behavior with typed handler matching.
5. Include virtual-call target completeness and unknown external overrides in call summaries.
6. Add independent litmus tests and compiler-differential tests for each supported memory-order and exception rule.
7. Return `INCONCLUSIVE` whenever the translation unit escapes the modeled concurrency or exception profile. The current frontend gate emits `C013`/`C014` warnings and omits the affected function from IR; downstream callers must preserve that non-analysis state.

The source coverage gate can be checked with `scripts/smoke-source-feature-gate.sh`. The model contracts can be run with `scripts/smoke-concurrency-model.sh` and `scripts/smoke-control-effects.sh`. Until the source extraction and proof integration steps above are present, no product text should claim comprehensive C++ concurrency or exception verification.

## Source coverage gates (2.9.1 engineering update)

The Clang frontend now conservatively excludes additional concurrency-bearing functions before AVIR lowering. In addition to thread, mutex, condition-variable, and atomic operations, the source audit recognizes common C++ asynchronous facilities (`std::async`, futures, promises, packaged tasks, stop tokens), `call_once`, atomic wait/notify/fence operations, and additional timed/shared synchronization primitives. Recognized functions receive diagnostic `C014`.

The frontend also excludes functions containing coroutine AST constructs (`co_await`, `co_yield`, `co_return`) and recognized non-local control-transfer APIs (`setjmp`/`longjmp` family) with diagnostic `C015`. These constructs can invalidate the current intraprocedural CFG and lifetime assumptions. This is a conservative AST coverage gate, not a coroutine, concurrency, or exception semantics implementation. Unknown wrappers, indirect calls, macro-expanded APIs with missing source references, and platform-specific mechanisms may remain undetected. The analyzer must not interpret absence of these diagnostics as proof that a function is free of concurrency or non-local control transfer.


## Atomic source intake hardening in 3.0.1

The source gate now also recognizes C11 `_Atomic` types and common C11 library operations (`atomic_*` and `__c11_atomic_*`), along with compiler atomic builtins in the `__atomic_*` and `__sync_*` families. Such functions are excluded with `C014` until their ordering, modification-order, fence, and reads-from semantics are extracted from source and consumed by the analysis domains. This is an explicit coverage gate, not a race detector or an atomic-correctness proof. A custom wrapper or unrecognized API may still evade name-based recognition and requires manual review. The regression is `scripts/smoke-source-feature-gate.sh`.
