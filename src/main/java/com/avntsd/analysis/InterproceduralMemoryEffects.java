package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Conservative may-effect summaries for supported pointer-parameter read/write/deallocation/escape flows. */
public final class InterproceduralMemoryEffects {
    private InterproceduralMemoryEffects() {}

    public enum Kind { READ, WRITE, DEALLOCATE, ESCAPE, UNKNOWN }
    public record Effect(String parameter, String path, Kind kind, Long constantWriteValue) {
        public Effect(String parameter, String path, Kind kind) { this(parameter, path, kind, null); }
        public Effect {
            if (parameter == null || parameter.isBlank()) throw new IllegalArgumentException("formal parameter is required");
            path = path == null ? "" : path;
            Objects.requireNonNull(kind);
            if (kind != Kind.WRITE && constantWriteValue != null)
                throw new IllegalArgumentException("only WRITE effects may carry a constant value");
        }
        public String display() { return parameter + path + ":" + kind + (constantWriteValue == null ? "" : "=" + constantWriteValue); }
    }
    public record Summary(String symbol, String function, List<String> parameters, Set<Effect> effects,
                          boolean complete, String reason) {
        public Summary {
            parameters = List.copyOf(parameters);
            Set<Effect> ordered = new TreeSet<>(Comparator.comparing(Effect::display));
            ordered.addAll(effects == null ? Set.of() : effects);
            effects = Collections.unmodifiableSet(ordered);
            reason = reason == null ? "" : reason;
        }
    }
    /** Summary map keys are local canonical symbols or project-qualified function identities. */
    public record Result(Map<String, Summary> summaries) {
        public Result { summaries = Collections.unmodifiableMap(new TreeMap<>(summaries)); }
    }

    private record Origin(String parameter, String path) {
        Origin append(String suffix) { return new Origin(parameter, path + suffix); }
    }
    private enum ResolutionStatus { RESOLVED, UNRESOLVED, AMBIGUOUS }
    private record Target(ResolutionStatus status, Ir.Function function, String key, List<String> candidates, String reason) {}
    private interface Resolver {
        String key(Ir.Function function);
        Target resolve(Ir.Call call);
    }

    public static Result analyze(Ir.Module module) {
        FunctionIndex index = FunctionIndex.of(module);
        Resolver resolver = new Resolver() {
            @Override public String key(Ir.Function function) { return function.symbol(); }
            @Override public Target resolve(Ir.Call call) {
                FunctionIndex.Resolution resolution = index.resolve(call);
                return new Target(ResolutionStatus.valueOf(resolution.status().name()), resolution.function(),
                        resolution.resolved() ? resolution.function().symbol() : null,
                        resolution.candidates(), resolution.reason());
            }
        };
        Set<String> recursive = new HashSet<>();
        for (Set<String> component : InterproceduralAnalysis.analyze(module).callGraph().recursiveComponents()) recursive.addAll(component);
        return analyzeFunctions(module.functions(), resolver, recursive);
    }

    /** Project-wide memory summaries; unknown or ambiguous targets retain UNKNOWN may-effects. */
    public static Result analyzeProject(Collection<Ir.Module> modules) {
        ProjectFunctionIndex index = new ProjectFunctionIndex(modules);
        Resolver resolver = new Resolver() {
            @Override public String key(Ir.Function function) { return index.key(function); }
            @Override public Target resolve(Ir.Call call) {
                ProjectFunctionIndex.Resolution resolution = index.resolve(call);
                return new Target(ResolutionStatus.valueOf(resolution.status().name()),
                        resolution.resolved() ? resolution.target().function() : null,
                        resolution.resolved() ? resolution.target().id() : null,
                        resolution.candidates(), resolution.reason());
            }
        };
        Set<String> recursive = new HashSet<>();
        for (Set<String> component : InterproceduralAnalysis.analyzeProject(modules).callGraph().recursiveComponents()) recursive.addAll(component);
        return analyzeFunctions(index.entries().stream().map(ProjectFunctionIndex.Entry::function).toList(), resolver, recursive);
    }

    private static Result analyzeFunctions(Collection<Ir.Function> functions, Resolver resolver, Set<String> recursive) {
        Map<String, Summary> cache = new TreeMap<>();
        for (Ir.Function function : functions) summarize(function, resolver, cache, new LinkedHashSet<>(), recursive);
        return new Result(cache);
    }

    private static Summary summarize(Ir.Function function, Resolver resolver,
                                     Map<String, Summary> cache, Set<String> active, Set<String> recursive) {
        String functionKey = resolver.key(function);
        Summary prior = cache.get(functionKey);
        if (prior != null) return prior;
        if (!active.add(functionKey))
            return new Summary(function.symbol(), function.name(), function.params(), Set.of(), false, "recursive summary dependency");

        try {
            Map<String, Origin> origins = new HashMap<>();
            Set<String> pointerParameters = new TreeSet<>();
            for (String parameter : function.params()) {
                Ir.ValueType type = function.variableTypes().get(parameter);
                if (type != null && type.isPointer()) {
                    origins.put(parameter, new Origin(parameter, ""));
                    pointerParameters.add(parameter);
                }
            }
            Set<Effect> effects = new TreeSet<>(Comparator.comparing(Effect::display));
            List<String> reasons = new ArrayList<>();
            boolean complete = !recursive.contains(functionKey);
            if (!complete) reasons.add("recursive call component prevents a complete memory-effect summary");
            if (hasControlFlowCycle(function)) {
                complete = false;
                reasons.add("cyclic CFG prevents complete path-sensitive pointer-origin propagation");
            }
            Set<String> represented = function.variables();
            for (Ir.Block block : function.blocks().values()) {
                for (Ir.Stmt statement : block.stmts()) {
                    Set<String> referenced = referencedVariables(statement);
                    referenced.removeAll(represented);
                    if (!referenced.isEmpty()) {
                        complete = false;
                        reasons.add("unmodeled global or external variable reference(s): " + new TreeSet<>(referenced));
                    }
                }
                if (block.term() instanceof Ir.Branch branch) {
                    Set<String> referenced = new TreeSet<>(Expr.vars(branch.cond()));
                    referenced.removeAll(represented);
                    if (!referenced.isEmpty()) {
                        complete = false;
                        reasons.add("unmodeled global or external variable reference(s): " + referenced);
                    }
                } else if (block.term() instanceof Ir.Return returned && returned.value() != null) {
                    Set<String> referenced = new TreeSet<>(Expr.vars(returned.value()));
                    referenced.removeAll(represented);
                    if (!referenced.isEmpty()) {
                        complete = false;
                        reasons.add("unmodeled global or external variable reference(s): " + referenced);
                    }
                }
            }

            for (Ir.Block block : function.blocks().values()) {
                if (block.term() instanceof Ir.Branch) {
                    complete = false;
                    reasons.add("branching CFG: effects are a may-summary, not a path-complete proof");
                }
                for (Ir.Stmt statement : block.stmts()) {
                    if (statement instanceof Ir.AddressOf address) origins.remove(address.pointer());
                    else if (statement instanceof Ir.HeapAddress address) origins.remove(address.pointer());
                    else if (statement instanceof Ir.Allocate allocation) origins.remove(allocation.pointer());
                    else if (statement instanceof Ir.PointerCopy copy) {
                        Origin origin = origins.get(copy.source());
                        if (origin == null) origins.remove(copy.pointer()); else origins.put(copy.pointer(), origin);
                    } else if (statement instanceof Ir.HeapField field) {
                        Origin origin = origins.get(field.source());
                        if (origin == null) origins.remove(field.pointer());
                        else origins.put(field.pointer(), origin.append(field.unionMember() ? ".union(" + field.field() + ")" : ".field(" + field.field() + ")"));
                    } else if (statement instanceof Ir.HeapIndex index) {
                        Origin origin = origins.get(index.source());
                        if (origin == null) origins.remove(index.pointer());
                        else origins.put(index.pointer(), origin.append(index.boundsProven() && index.index() != null ? "[" + index.index() + "]" : "[*]"));
                    } else if (statement instanceof Ir.Load load) add(effects, origins.get(load.pointer()), Kind.READ);
                    else if (statement instanceof Ir.HeapLoad load) add(effects, origins.get(load.pointer()), Kind.READ);
                    else if (statement instanceof Ir.Store store) addWrite(effects, origins.get(store.pointer()), store.value());
                    else if (statement instanceof Ir.HeapStore store) addWrite(effects, origins.get(store.pointer()), store.value());
                    else if (statement instanceof Ir.Deallocate deallocate) add(effects, origins.get(deallocate.pointer()), Kind.DEALLOCATE);
                    else if (statement instanceof Ir.Unsupported unsupported) {
                        complete = false;
                        reasons.add("unsupported statement at line " + unsupported.loc().line());
                        for (String parameter : pointerParameters) effects.add(new Effect(parameter, "[*]", Kind.UNKNOWN));
                    } else if (statement instanceof Ir.Call call) {
                        Target target = resolver.resolve(call);
                        if (target.status() != ResolutionStatus.RESOLVED) {
                            complete = false;
                            reasons.add(target.status().name().toLowerCase(Locale.ROOT) + " callee " + call.callee() + ": " + target.reason());
                            addUnknownForCall(effects, origins, pointerParameters, call);
                            continue;
                        }
                        Ir.Function callee = target.function();
                        Summary calleeSummary = summarize(callee, resolver, cache, active, recursive);
                        if (!calleeSummary.complete()) {
                            complete = false;
                            reasons.add("callee " + call.callee() + " has incomplete memory effects");
                            addUnknownForCall(effects, origins, pointerParameters, call);
                        }
                        for (Effect effect : calleeSummary.effects()) {
                            int parameterIndex = callee.params().indexOf(effect.parameter());
                            if (parameterIndex < 0 || parameterIndex >= call.args().size()) {
                                complete = false;
                                reasons.add("callee parameter mapping failed for " + call.callee());
                                continue;
                            }
                            Expr actual = call.args().get(parameterIndex);
                            if (actual instanceof Expr.Var variable) {
                                Origin callerOrigin = origins.get(variable.name());
                                if (callerOrigin != null)
                                    effects.add(new Effect(callerOrigin.parameter(), callerOrigin.path() + effect.path(), effect.kind(), effect.constantWriteValue()));
                            } else if (effect.kind() != Kind.READ || !effect.path().isEmpty()) {
                                complete = false;
                                reasons.add("non-variable pointer argument at call to " + call.callee());
                            }
                        }
                    }
                }
                if (block.term() instanceof Ir.Return returned && returned.value() instanceof Expr.Var variable) {
                    Origin origin = origins.get(variable.name());
                    if (origin != null) add(effects, origin, Kind.ESCAPE);
                }
            }
            Map<String,Set<String>> writeValues = new HashMap<>();
            Map<String,Set<Kind>> mutationKinds = new HashMap<>();
            Set<String> conflictingWrites = new TreeSet<>(), conflictingMutations = new TreeSet<>();
            for (Effect effect : effects) {
                String location = effect.parameter() + effect.path();
                if (effect.kind() == Kind.WRITE) writeValues.computeIfAbsent(location, ignored -> new HashSet<>())
                        .add(effect.constantWriteValue() == null ? "UNKNOWN_VALUE" : effect.constantWriteValue().toString());
                if (effect.kind() != Kind.READ) mutationKinds.computeIfAbsent(location, ignored -> new HashSet<>()).add(effect.kind());
            }
            writeValues.forEach((location, values) -> { if (values.size() > 1) conflictingWrites.add(location); });
            mutationKinds.forEach((location, kinds) -> {
                if (kinds.size() > 1 && (kinds.contains(Kind.DEALLOCATE) || kinds.contains(Kind.ESCAPE) || kinds.contains(Kind.UNKNOWN)))
                    conflictingMutations.add(location);
            });
            if (!conflictingWrites.isEmpty() || !conflictingMutations.isEmpty()) {
                complete = false;
                if (!conflictingWrites.isEmpty()) reasons.add("multiple distinct writes to the same abstract location have no ordered value summary: " + conflictingWrites);
                if (!conflictingMutations.isEmpty()) reasons.add("incompatible lifetime/escape mutations on the same abstract location: " + conflictingMutations);
            }
            Summary result = new Summary(function.symbol(), function.name(), function.params(), effects, complete,
                    complete ? "all represented pointer effects resolved by canonical symbol" : String.join("; ", new LinkedHashSet<>(reasons)));
            cache.put(functionKey, result);
            return result;
        } finally {
            active.remove(functionKey);
        }
    }

    private static void addUnknownForCall(Set<Effect> effects, Map<String, Origin> origins,
                                          Set<String> pointerParameters, Ir.Call call) {
        Set<String> pointerActuals = new TreeSet<>();
        for (Expr argument : call.args()) if (argument instanceof Expr.Var variable) pointerActuals.add(variable.name());
        for (String name : pointerActuals) {
            Origin origin = origins.get(name);
            if (origin != null) effects.add(new Effect(origin.parameter(), origin.path().isEmpty() ? "[*]" : origin.path() + "[*]", Kind.UNKNOWN));
        }
        // If frontend metadata did not preserve a usable argument-to-origin mapping,
        // invalidate every pointer parameter instead of claiming a narrow effect.
        if (pointerActuals.isEmpty()) for (String parameter : pointerParameters)
            effects.add(new Effect(parameter, "[*]", Kind.UNKNOWN));
    }

    private static Set<String> referencedVariables(Ir.Stmt statement) {
        Set<String> names = new TreeSet<>();
        if (statement instanceof Ir.Assign value) names.addAll(Expr.vars(value.expr()));
        else if (statement instanceof Ir.Call call) for (Expr argument : call.args()) names.addAll(Expr.vars(argument));
        else if (statement instanceof Ir.Store store) names.addAll(Expr.vars(store.value()));
        else if (statement instanceof Ir.HeapStore store) names.addAll(Expr.vars(store.value()));
        return names;
    }

    private static boolean hasControlFlowCycle(Ir.Function function) {
        Set<String> visiting = new HashSet<>(), visited = new HashSet<>();
        for (String block : function.blocks().keySet())
            if (cycle(block, function, visiting, visited)) return true;
        return false;
    }
    private static boolean cycle(String block, Ir.Function function, Set<String> visiting, Set<String> visited) {
        if (visiting.contains(block)) return true;
        if (!visited.add(block)) return false;
        visiting.add(block);
        for (String successor : function.successors(block))
            if (function.blocks().containsKey(successor) && cycle(successor, function, visiting, visited)) return true;
        visiting.remove(block);
        return false;
    }
    private static void add(Set<Effect> effects, Origin origin, Kind kind) {
        if (origin != null) effects.add(new Effect(origin.parameter(), origin.path(), kind));
    }
    private static void addWrite(Set<Effect> effects, Origin origin, Expr value) {
        if (origin == null) return;
        java.util.OptionalLong evaluated = Expr.vars(value).isEmpty() ? Concrete.tryEval(value, Map.of()) : java.util.OptionalLong.empty();
        effects.add(new Effect(origin.parameter(), origin.path(), Kind.WRITE,
                evaluated.isPresent() ? evaluated.getAsLong() : null));
    }
}
