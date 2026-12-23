package com.avntsd.analysis;

import com.avntsd.ir.Ir;
import java.util.*;

/** Conservative project-wide direct-call graph using canonical project symbol resolution. */
public final class ProjectCallGraph {
    private ProjectCallGraph() {}
    public record Result(Map<String, Set<String>> edges, Map<String, Set<String>> unresolved,
                         Map<String, Set<String>> ambiguous, Map<String, List<String>> definitions,
                         List<Set<String>> recursiveComponents, int translationUnits) {}

    public static Result analyze(List<Ir.Module> modules) {
        ProjectFunctionIndex index = new ProjectFunctionIndex(modules);
        Map<String, Set<String>> edges = new TreeMap<>(), unresolved = new TreeMap<>(), ambiguous = new TreeMap<>();
        for (ProjectFunctionIndex.Entry entry : index.entries()) {
            Set<String> resolved = new TreeSet<>(), missing = new TreeSet<>(), uncertain = new TreeSet<>();
            for (Ir.Block block : entry.function().blocks().values()) for (Ir.Stmt stmt : block.stmts()) if (stmt instanceof Ir.Call call) {
                ProjectFunctionIndex.Resolution target = index.resolve(call);
                switch (target.status()) {
                    case RESOLVED -> resolved.add(target.target().id());
                    case UNRESOLVED -> missing.add(call.callee() + " [" + target.reason() + "]");
                    case AMBIGUOUS -> uncertain.add(call.callee() + " candidates=" + target.candidates());
                }
            }
            edges.put(entry.id(), Set.copyOf(resolved));
            unresolved.put(entry.id(), Set.copyOf(missing));
            ambiguous.put(entry.id(), Set.copyOf(uncertain));
        }
        Map<String, List<String>> definitions = new TreeMap<>();
        index.definitionsByName().forEach((name, values) -> definitions.put(name, values.stream().map(ProjectFunctionIndex.Entry::id).toList()));
        return new Result(Map.copyOf(edges), Map.copyOf(unresolved), Map.copyOf(ambiguous),
                Map.copyOf(definitions), sccs(edges), modules.size());
    }

    private static List<Set<String>> sccs(Map<String, Set<String>> graph) {
        Map<String,Integer> index = new HashMap<>(), low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>(); Set<String> on = new HashSet<>();
        List<Set<String>> all = new ArrayList<>(); int[] next = {0};
        for (String v : graph.keySet()) if (!index.containsKey(v)) visit(v, graph, index, low, stack, on, all, next);
        return all.stream().filter(c -> c.size() > 1 || graph.getOrDefault(c.iterator().next(), Set.of()).contains(c.iterator().next()))
                .map(c -> Collections.unmodifiableSet(new TreeSet<>(c))).toList();
    }
    private static void visit(String v, Map<String,Set<String>> graph, Map<String,Integer> index, Map<String,Integer> low,
                              Deque<String> stack, Set<String> on, List<Set<String>> out, int[] next) {
        index.put(v,next[0]); low.put(v,next[0]++); stack.push(v); on.add(v);
        for (String w : graph.getOrDefault(v,Set.of())) {
            if (!index.containsKey(w)) { visit(w,graph,index,low,stack,on,out,next); low.put(v,Math.min(low.get(v),low.get(w))); }
            else if (on.contains(w)) low.put(v,Math.min(low.get(v),index.get(w)));
        }
        if (low.get(v).equals(index.get(v))) { Set<String> c = new TreeSet<>(); String w;
            do { w=stack.pop(); on.remove(w); c.add(w); } while (!w.equals(v)); out.add(c); }
    }
}
