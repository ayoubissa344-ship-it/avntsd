package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import com.avntsd.solver.SmtLib;
import java.util.*;

/** Canonical-symbol scalar call summaries for supported acyclic straight-line functions. */
public final class InterproceduralAnalysis {
    private InterproceduralAnalysis() {}

    public record CallGraph(Map<String, Set<String>> edges, Map<String, Set<String>> unresolved,
                            Map<String, Set<String>> ambiguous, List<Set<String>> recursiveComponents) {
        public CallGraph {
            edges = freezeSets(edges); unresolved = freezeSets(unresolved); ambiguous = freezeSets(ambiguous);
            recursiveComponents = recursiveComponents.stream().map(c -> Collections.unmodifiableSet(new TreeSet<>(c))).toList();
        }
    }
    public record Summary(String symbol, String function, List<String> parameters, Expr returnExpression,
                          boolean complete, String reason) {
        public Summary { parameters = List.copyOf(parameters); reason = reason == null ? "" : reason; }
    }
    public record Result(CallGraph callGraph, Map<String, Summary> summaries) {
        public Result { summaries = Collections.unmodifiableMap(new TreeMap<>(summaries)); }
    }
    /** Project summaries are keyed by source-file-qualified function identity. */
    public record ProjectResult(CallGraph callGraph, Map<String, Summary> summaries) {
        public ProjectResult { summaries = Collections.unmodifiableMap(new TreeMap<>(summaries)); }
    }

    private enum ResolutionStatus { RESOLVED, UNRESOLVED, AMBIGUOUS }
    private record Target(ResolutionStatus status, Ir.Function function, String key,
                          List<String> candidates, String reason) {}
    private interface Resolver {
        String key(Ir.Function function);
        Target resolve(Ir.Call call);
    }

    private static Map<String, Set<String>> freezeSets(Map<String, Set<String>> source) {
        Map<String, Set<String>> result = new TreeMap<>();
        source.forEach((key, value) -> result.put(key, Collections.unmodifiableSet(new TreeSet<>(value))));
        return Collections.unmodifiableMap(result);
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
        AnalysisOutput output = analyzeFunctions(module.functions(), resolver);
        return new Result(output.callGraph(), output.summaries());
    }

    /**
     * Analyze all modules through one symbol index. A target must be unique across
     * the project; duplicate canonical definitions remain ambiguous and do not
     * contribute substituted summaries.
     */
    public static ProjectResult analyzeProject(Collection<Ir.Module> modules) {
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
        AnalysisOutput output = analyzeFunctions(index.entries().stream().map(ProjectFunctionIndex.Entry::function).toList(), resolver);
        return new ProjectResult(output.callGraph(), output.summaries());
    }

    private record AnalysisOutput(CallGraph callGraph, Map<String, Summary> summaries) {}

    private static AnalysisOutput analyzeFunctions(Collection<Ir.Function> functions, Resolver resolver) {
        Map<String, Set<String>> edges = new TreeMap<>(), unresolved = new TreeMap<>(), ambiguous = new TreeMap<>();
        for (Ir.Function function : functions) {
            String caller = resolver.key(function);
            Set<String> resolved = new TreeSet<>(), missing = new TreeSet<>(), uncertain = new TreeSet<>();
            for (Ir.Block block : function.blocks().values()) for (Ir.Stmt stmt : block.stmts()) if (stmt instanceof Ir.Call call) {
                Target target = resolver.resolve(call);
                switch (target.status()) {
                    case RESOLVED -> resolved.add(target.key());
                    case UNRESOLVED -> missing.add(call.callee() + " [" + target.reason() + "]");
                    case AMBIGUOUS -> uncertain.add(call.callee() + " candidates=" + target.candidates());
                }
            }
            edges.put(caller, resolved); unresolved.put(caller, missing); ambiguous.put(caller, uncertain);
        }
        CallGraph graph = new CallGraph(edges, unresolved, ambiguous, sccs(edges));
        Map<String, Summary> summaries = new TreeMap<>();
        Set<String> active = new LinkedHashSet<>();
        for (Ir.Function function : functions) summarize(function, resolver, summaries, active);
        return new AnalysisOutput(graph, summaries);
    }

    private static Summary summarize(Ir.Function function, Resolver resolver,
                                     Map<String, Summary> known, Set<String> active) {
        String key = resolver.key(function);
        Summary cached = known.get(key);
        if (cached != null) return cached;
        if (!active.add(key)) return bad(function, "recursive summary dependency");
        try {
            Map<String, Expr> env = new TreeMap<>();
            for (String parameter : function.params()) env.put(parameter, new Expr.Var(parameter));
            Set<String> seen = new HashSet<>();
            String id = function.entry();
            for (int steps = 0; steps <= function.blocks().size(); steps++) {
                if (!seen.add(id)) return putBad(function, key, known, "cycle or loop");
                Ir.Block block = function.blocks().get(id);
                if (block == null) return putBad(function, key, known, "dangling CFG target");
                for (Ir.Stmt statement : block.stmts()) {
                    if (statement instanceof Ir.Assign assign) {
                        Set<String> missing = new TreeSet<>(Expr.vars(assign.expr())); missing.removeAll(env.keySet());
                        if (!missing.isEmpty()) return putBad(function, key, known, "assignment reads unmodelled state: " + missing);
                        env.put(assign.var(), SmtLib.substitute(assign.expr(), env));
                    } else if (statement instanceof Ir.Call call) {
                        Set<String> missingArgs = new TreeSet<>();
                        for (Expr argument : call.args()) missingArgs.addAll(Expr.vars(argument));
                        missingArgs.removeAll(env.keySet());
                        if (!missingArgs.isEmpty()) return putBad(function, key, known, "call arguments read unmodelled state: " + missingArgs);
                        Target target = resolver.resolve(call);
                        if (target.status() != ResolutionStatus.RESOLVED) return putBad(function, key, known,
                                target.status().name().toLowerCase(Locale.ROOT) + " callee '" + call.callee() + "': " + target.reason());
                        Ir.Function calleeFunction = target.function();
                        if (call.var() == null) return putBad(function, key, known, "void call may have unmodelled side effects: " + call.callee());
                        Summary callee = known.get(target.key());
                        if (callee == null) callee = summarize(calleeFunction, resolver, known, active);
                        if (callee == null || !callee.complete()) return putBad(function, key, known,
                                "callee summary unavailable: " + call.callee() + (callee == null ? "" : " (" + callee.reason() + ")"));
                        if (callee.parameters().size() != call.args().size()) return putBad(function, key, known, "call arity mismatch: " + call.callee());
                        Map<String, Expr> substitutions = new TreeMap<>();
                        for (int i = 0; i < call.args().size(); i++)
                            substitutions.put(callee.parameters().get(i), SmtLib.substitute(call.args().get(i), env));
                        env.put(call.var(), SmtLib.substitute(callee.returnExpression(), substitutions));
                    } else return putBad(function, key, known, "unsupported statement in function body");
                }
                switch (block.term()) {
                    case Ir.Return returned -> {
                        if (returned.value() == null) return putBad(function, key, known, "void or valueless return");
                        Set<String> missing = new TreeSet<>(Expr.vars(returned.value())); missing.removeAll(env.keySet());
                        if (!missing.isEmpty()) return putBad(function, key, known, "return reads unmodelled state: " + missing);
                        Summary summary = new Summary(function.symbol(), function.name(), function.params(),
                                SmtLib.substitute(returned.value(), env), true,
                                "single acyclic path; callees resolved by canonical project or module symbol");
                        known.put(key, summary);
                        return summary;
                    }
                    case Ir.Goto go -> id = go.target();
                    case Ir.Branch ignored -> { return putBad(function, key, known, "branching control flow"); }
                }
            }
            return putBad(function, key, known, "path bound exceeded");
        } finally {
            active.remove(key);
        }
    }

    private static Summary putBad(Ir.Function function, String key, Map<String, Summary> cache, String reason) {
        Summary summary = bad(function, reason);
        cache.put(key, summary);
        return summary;
    }
    private static Summary bad(Ir.Function function, String reason) {
        return new Summary(function.symbol(), function.name(), function.params(), null, false, reason);
    }

    private static List<Set<String>> sccs(Map<String, Set<String>> graph) {
        Map<String,Integer> index = new HashMap<>(), low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>(); Set<String> on = new HashSet<>();
        List<Set<String>> all = new ArrayList<>(); int[] next = {0};
        for (String vertex : graph.keySet()) if (!index.containsKey(vertex)) strong(vertex, graph, index, low, stack, on, all, next);
        return all.stream().filter(component -> component.size() > 1
                || graph.getOrDefault(component.iterator().next(), Set.of()).contains(component.iterator().next()))
                .map(component -> Collections.unmodifiableSet(new TreeSet<>(component))).toList();
    }
    private static void strong(String vertex, Map<String,Set<String>> graph, Map<String,Integer> index,
                               Map<String,Integer> low, Deque<String> stack, Set<String> on,
                               List<Set<String>> out, int[] next) {
        index.put(vertex, next[0]); low.put(vertex, next[0]++); stack.push(vertex); on.add(vertex);
        for (String target : graph.getOrDefault(vertex, Set.of())) {
            if (!index.containsKey(target)) { strong(target, graph, index, low, stack, on, out, next); low.put(vertex, Math.min(low.get(vertex), low.get(target))); }
            else if (on.contains(target)) low.put(vertex, Math.min(low.get(vertex), index.get(target)));
        }
        if (low.get(vertex).equals(index.get(vertex))) {
            Set<String> component = new TreeSet<>(); String current;
            do { current = stack.pop(); on.remove(current); component.add(current); } while (!current.equals(vertex));
            out.add(component);
        }
    }
}
