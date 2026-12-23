package com.avntsd.analysis;

import com.avntsd.ir.Ir;
import java.util.*;

/**
 * Project-wide definition index. A canonical symbol is usable only when exactly
 * one definition exists in the indexed project; legacy display-name fallback is
 * allowed only when that display name is globally unique.
 */
public final class ProjectFunctionIndex {
    public enum Status { RESOLVED, UNRESOLVED, AMBIGUOUS }

    public record Entry(String id, Ir.Module module, Ir.Function function) {
        public Entry {
            Objects.requireNonNull(id);
            Objects.requireNonNull(module);
            Objects.requireNonNull(function);
        }
    }

    public record Resolution(Status status, Entry target, List<String> candidates, String reason) {
        public Resolution {
            Objects.requireNonNull(status);
            candidates = List.copyOf(candidates == null ? List.of() : candidates);
            reason = reason == null ? "" : reason;
        }
        public boolean resolved() { return status == Status.RESOLVED && target != null; }
    }

    private final List<Entry> entries;
    private final Map<String, List<Entry>> bySymbol;
    private final Map<String, List<Entry>> byName;
    private final IdentityHashMap<Ir.Function, Entry> byFunction;

    public ProjectFunctionIndex(Collection<Ir.Module> modules) {
        List<Entry> all = new ArrayList<>();
        Map<String, List<Entry>> symbols = new TreeMap<>();
        Map<String, List<Entry>> names = new TreeMap<>();
        IdentityHashMap<Ir.Function, Entry> identities = new IdentityHashMap<>();
        for (Ir.Module module : modules) {
            for (Ir.Function function : module.functions()) {
                String id = identity(module, function);
                Entry entry = new Entry(id, module, function);
                all.add(entry);
                symbols.computeIfAbsent(function.symbol(), ignored -> new ArrayList<>()).add(entry);
                names.computeIfAbsent(function.name(), ignored -> new ArrayList<>()).add(entry);
                identities.put(function, entry);
            }
        }
        all.sort(Comparator.comparing(Entry::id));
        this.entries = List.copyOf(all);
        this.bySymbol = freeze(symbols);
        this.byName = freeze(names);
        this.byFunction = identities;
    }

    public List<Entry> entries() { return entries; }
    public Entry entry(Ir.Function function) { return byFunction.get(function); }
    public String key(Ir.Function function) {
        Entry entry = byFunction.get(function);
        if (entry == null) throw new IllegalArgumentException("function is not part of this project index");
        return entry.id();
    }
    public Map<String, List<Entry>> definitionsByName() { return byName; }
    public Map<String, List<Entry>> definitionsBySymbol() { return bySymbol; }

    public Resolution resolve(Ir.Call call) {
        String symbol = call.calleeSymbol();
        if (symbol != null && !symbol.isBlank()) {
            List<Entry> matches = bySymbol.getOrDefault(symbol, List.of());
            if (matches.size() == 1)
                return new Resolution(Status.RESOLVED, matches.getFirst(), List.of(matches.getFirst().id()), "unique project-wide canonical symbol match");
            if (matches.size() > 1) return ambiguous(matches, "canonical symbol '" + symbol + "' has multiple project definitions");
            return new Resolution(Status.UNRESOLVED, null, List.of(), "canonical symbol '" + symbol + "' has no project definition");
        }
        List<Entry> matches = byName.getOrDefault(call.callee(), List.of());
        if (matches.size() == 1)
            return new Resolution(Status.RESOLVED, matches.getFirst(), List.of(matches.getFirst().id()), "unique project-wide display-name fallback for legacy IR");
        if (matches.size() > 1) return ambiguous(matches, "legacy call name '" + call.callee() + "' is not unique project-wide");
        return new Resolution(Status.UNRESOLVED, null, List.of(), "no project definition for '" + call.callee() + "'");
    }

    public static String identity(Ir.Module module, Ir.Function function) {
        return module.sourceFile() + "::" + function.name() + "@" + function.symbol();
    }

    private static Resolution ambiguous(List<Entry> entries, String reason) {
        return new Resolution(Status.AMBIGUOUS, null, entries.stream().map(Entry::id).sorted().toList(), reason);
    }

    private static Map<String, List<Entry>> freeze(Map<String, List<Entry>> source) {
        Map<String, List<Entry>> result = new TreeMap<>();
        source.forEach((key, values) -> result.put(key, values.stream().sorted(Comparator.comparing(Entry::id)).toList()));
        return Collections.unmodifiableMap(result);
    }
}
