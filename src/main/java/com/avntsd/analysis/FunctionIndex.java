package com.avntsd.analysis;

import com.avntsd.ir.Ir;
import java.util.*;

/**
 * Canonical per-module function index. Calls carrying a Clang-derived symbol are
 * resolved only by that identity; display-name fallback is reserved for legacy IR
 * without symbol metadata and is allowed only when the name is unique.
 */
public final class FunctionIndex {
    public enum Status { RESOLVED, UNRESOLVED, AMBIGUOUS }

    public record Resolution(Status status, Ir.Function function, List<String> candidates, String reason) {
        public Resolution {
            Objects.requireNonNull(status);
            candidates = List.copyOf(candidates == null ? List.of() : candidates);
            reason = reason == null ? "" : reason;
        }
        public boolean resolved() { return status == Status.RESOLVED && function != null; }
    }

    private final Map<String, List<Ir.Function>> bySymbol;
    private final Map<String, List<Ir.Function>> byName;

    public FunctionIndex(Collection<Ir.Function> functions) {
        Map<String, List<Ir.Function>> symbols = new TreeMap<>();
        Map<String, List<Ir.Function>> names = new TreeMap<>();
        for (Ir.Function function : functions) {
            symbols.computeIfAbsent(function.symbol(), ignored -> new ArrayList<>()).add(function);
            names.computeIfAbsent(function.name(), ignored -> new ArrayList<>()).add(function);
        }
        this.bySymbol = freeze(symbols);
        this.byName = freeze(names);
    }

    public static FunctionIndex of(Ir.Module module) { return new FunctionIndex(module.functions()); }

    private static Map<String, List<Ir.Function>> freeze(Map<String, List<Ir.Function>> source) {
        Map<String, List<Ir.Function>> result = new TreeMap<>();
        source.forEach((key, value) -> result.put(key, value.stream()
                .sorted(Comparator.comparing(Ir.Function::name).thenComparing(Ir.Function::symbol)).toList()));
        return Collections.unmodifiableMap(result);
    }

    public Map<String, Ir.Function> uniqueSymbolDefinitions() {
        Map<String, Ir.Function> result = new TreeMap<>();
        bySymbol.forEach((symbol, functions) -> { if (functions.size() == 1) result.put(symbol, functions.getFirst()); });
        return Collections.unmodifiableMap(result);
    }

    public Resolution resolve(Ir.Call call) {
        String symbol = call.calleeSymbol();
        if (symbol != null && !symbol.isBlank()) {
            List<Ir.Function> matches = bySymbol.getOrDefault(symbol, List.of());
            if (matches.size() == 1) return new Resolution(Status.RESOLVED, matches.getFirst(), List.of(symbol), "canonical symbol match");
            if (matches.size() > 1) return ambiguous(matches, "multiple definitions share canonical symbol '" + symbol + "'");
            return new Resolution(Status.UNRESOLVED, null, List.of(), "canonical symbol '" + symbol + "' has no definition in this module");
        }
        List<Ir.Function> matches = byName.getOrDefault(call.callee(), List.of());
        if (matches.size() == 1) return new Resolution(Status.RESOLVED, matches.getFirst(), List.of(matches.getFirst().symbol()),
                "unique display-name fallback for legacy IR");
        if (matches.size() > 1) return ambiguous(matches, "legacy call name '" + call.callee() + "' is not unique");
        return new Resolution(Status.UNRESOLVED, null, List.of(), "no local definition for '" + call.callee() + "'");
    }

    private static Resolution ambiguous(List<Ir.Function> matches, String reason) {
        List<String> ids = matches.stream().map(Ir.Function::symbol).sorted().toList();
        return new Resolution(Status.AMBIGUOUS, null, ids, reason);
    }

    public Ir.Function resolveOrNull(Ir.Call call) {
        Resolution resolution = resolve(call);
        return resolution.resolved() ? resolution.function() : null;
    }

    public String summaryKey(Ir.Call call) {
        Resolution resolution = resolve(call);
        return resolution.resolved() ? resolution.function().symbol() : null;
    }
}
