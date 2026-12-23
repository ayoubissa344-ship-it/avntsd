package com.avntsd.semantic;

import com.avntsd.lang.CppIntegerModel;
import com.avntsd.ir.Ir;
import java.math.BigInteger;
import java.util.*;

/**
 * Shared semantic index over normalized IR. It is the common source of truth for
 * type metadata, local pointer targets, memory-effect coverage, and cyclic CFG regions.
 * The index is deliberately conservative: it never turns an unknown target into a
 * singleton, and it never treats a prototype model as source-level proof coverage.
 */
public final class SemanticCore {
    private SemanticCore() {}

    public static final String UNKNOWN_LOCATION = "<unknown-location>";
    public static final String TARGET_PROFILE = "LP64";

    public record AliasFact(String left, String right, String relation) {}
    public record FunctionModel(String function,
                                Ir.ValueType returnType,
                                Map<String, Ir.ValueType> types,
                                Map<String, Set<String>> pointsTo,
                                List<AliasFact> aliases,
                                Set<String> cyclicBlocks,
                                int addressOperations,
                                int pointerCopies,
                                int loads,
                                int stores,
                                int objectAddresses,
                                int memberPaths,
                                int arrayPaths,
                                int allocations,
                                int deallocations,
                                int heapLoads,
                                int heapStores,
                                List<String> limitations) {}

    public record ConstantArithmetic(String operation, String sourceType,
                                     BigInteger left, BigInteger right,
                                     BigInteger result, String status,
                                     String operationType) {}

    public static FunctionModel analyze(Ir.Function function) {
        Map<String, Ir.ValueType> types = new TreeMap<>(function.variableTypes());
        Map<String, Set<String>> targets = new TreeMap<>();
        for (String parameter : function.params()) {
            Ir.ValueType t = types.get(parameter);
            if (t != null && t.isPointer()) targets.put(parameter, new TreeSet<>(Set.of(UNKNOWN_LOCATION)));
        }

        List<Map.Entry<String, String>> copies = new ArrayList<>();
        List<Ir.Stmt> pathDerivations = new ArrayList<>();
        int addresses = 0, pointerCopies = 0, loads = 0, stores = 0;
        int objectAddresses=0, memberPaths=0, arrayPaths=0, allocations=0, deallocations=0, heapLoads=0, heapStores=0;
        List<String> limitations = new ArrayList<>();
        for (Ir.Block block : function.blocks().values()) {
            for (Ir.Stmt stmt : block.stmts()) {
                if (stmt instanceof Ir.AddressOf a) {
                    targets.computeIfAbsent(a.pointer(), k -> new TreeSet<>()).add(a.location());
                    addresses++;
                } else if (stmt instanceof Ir.PointerCopy p) {
                    copies.add(Map.entry(p.pointer(), p.source()));
                    pointerCopies++;
                } else if (stmt instanceof Ir.Load) loads++;
                else if (stmt instanceof Ir.Store) stores++;
                else if (stmt instanceof Ir.HeapAddress a) { objectAddresses++; targets.computeIfAbsent(a.pointer(),k->new TreeSet<>()).add(AbstractHeap.Location.local(a.object()).canonical()); }
                else if (stmt instanceof Ir.HeapField) { memberPaths++; pathDerivations.add(stmt); }
                else if (stmt instanceof Ir.HeapIndex) { arrayPaths++; pathDerivations.add(stmt); }
                else if (stmt instanceof Ir.HeapLoad) heapLoads++;
                else if (stmt instanceof Ir.HeapStore) heapStores++;
                else if (stmt instanceof Ir.Allocate a) { allocations++; targets.computeIfAbsent(a.pointer(),k->new TreeSet<>()).add(AbstractHeap.Location.allocationInstance(a.site()).canonical()); }
                else if (stmt instanceof Ir.Deallocate) deallocations++;
            }
        }
        // Flow-insensitive, monotone may-points-to propagation over pointer-copy edges.
        boolean changed;
        int rounds = 0;
        int limit=Math.max(1,function.variables().size()+copies.size()+pathDerivations.size()+1);
        do {
            changed = false;
            for (Map.Entry<String, String> edge : copies) {
                Set<String> source = targets.get(edge.getValue());
                if (source == null || source.isEmpty()) continue;
                Set<String> destination = targets.computeIfAbsent(edge.getKey(), k -> new TreeSet<>());
                if (destination.addAll(source)) changed = true;
            }
            for (Ir.Stmt derivation : pathDerivations) {
                String destinationName, sourceName;
                Set<String> suffixes=new TreeSet<>();
                if(derivation instanceof Ir.HeapField field) {
                    destinationName=field.pointer(); sourceName=field.source();
                    Set<String> source=targets.get(sourceName); if(source==null||source.isEmpty())continue;
                    for(String base:source) {
                        if(base.equals(UNKNOWN_LOCATION)) suffixes.add(UNKNOWN_LOCATION);
                        else suffixes.add(AbstractHeap.Location.fromCanonical(canonicalRoot(base)).append(new AbstractHeap.Field(field.field(),field.unionMember())).canonical());
                    }
                } else if(derivation instanceof Ir.HeapIndex index) {
                    destinationName=index.pointer(); sourceName=index.source();
                    Set<String> source=targets.get(sourceName); if(source==null||source.isEmpty())continue;
                    for(String base:source) {
                        if(base.equals(UNKNOWN_LOCATION)) suffixes.add(UNKNOWN_LOCATION);
                        else suffixes.add(AbstractHeap.Location.fromCanonical(canonicalRoot(base)).append(new AbstractHeap.Index(index.index())).canonical());
                    }
                } else continue;
                Set<String> destination=targets.computeIfAbsent(destinationName,k->new TreeSet<>());
                if(destination.addAll(suffixes))changed=true;
            }
        } while (changed && ++rounds <= limit);
        for (Ir.Stmt derivation : pathDerivations) {
            String pointer=derivation instanceof Ir.HeapField f?f.pointer():((Ir.HeapIndex)derivation).pointer();
            Set<String> resolved=targets.computeIfAbsent(pointer,k->new TreeSet<>());
            if(resolved.isEmpty())resolved.add(UNKNOWN_LOCATION);
        }
        for (Map.Entry<String,String> edge : copies)
            targets.computeIfAbsent(edge.getKey(),k->new TreeSet<>()).addAll(targets.getOrDefault(edge.getValue(),Set.of(UNKNOWN_LOCATION)));
        for (Ir.ValueType type : types.values()) {
            if (type.kind() == Ir.TypeKind.UNKNOWN) limitations.add("unknown source type metadata is present");
        }
        for (Map.Entry<String, Set<String>> entry : targets.entrySet()) {
            if (entry.getValue().isEmpty()) entry.getValue().add(UNKNOWN_LOCATION);
        }
        List<AliasFact> aliases = new ArrayList<>();
        List<String> pointers = new ArrayList<>(targets.keySet());
        for (int i = 0; i < pointers.size(); i++) for (int j = i + 1; j < pointers.size(); j++) {
            String a = pointers.get(i), b = pointers.get(j);
            Set<String> ta = targets.get(a), tb = targets.get(b);
            String relation = classifyAlias(ta, tb);
            aliases.add(new AliasFact(a, b, relation));
        }
        Set<String> cyclic = cyclicBlocks(function);
        if (!cyclic.isEmpty()) limitations.add("cyclic CFG regions are identified, but arbitrary symbolic loop summaries are not inferred");
        if (loads + stores + heapLoads + heapStores > 0) limitations.add("source memory operations require a precise live target and initialized scalar cell; may-alias, unknown, and freed accesses remain inconclusive");
        return new FunctionModel(function.name(), function.returnType(), Collections.unmodifiableMap(types), freeze(targets),
                List.copyOf(aliases), Collections.unmodifiableSet(cyclic), addresses, pointerCopies,
                loads, stores, objectAddresses, memberPaths, arrayPaths, allocations, deallocations, heapLoads, heapStores,
                List.copyOf(new LinkedHashSet<>(limitations)));
    }

    public static ConstantArithmetic evaluate(String operation, String type, BigInteger left, BigInteger right) {
        CppIntegerModel.TargetModel profile = CppIntegerModel.lp64();
        CppIntegerModel.IntegerType source = profile.resolve(type)
                .orElseThrow(() -> new IllegalArgumentException("type is not supported by target profile " + TARGET_PROFILE + ": " + type));
        CppIntegerModel.ArithmeticResult result = switch (operation) {
            case "add" -> profile.add(source, left, source, right);
            case "sub" -> profile.subtract(source, left, source, right);
            default -> throw new IllegalArgumentException("operation must be add or sub");
        };
        return new ConstantArithmetic(operation, type, left, right, result.value(),
                result.overflow().name(), result.operationType().spelling());
    }


    /**
     * Classify two flow-insensitive points-to sets using the shared object-path semantics.
     * A pair is NO_ALIAS only when every candidate pair is provably disjoint; uncertainty
     * in either set is retained as MAY_ALIAS rather than collapsed into a clean result.
     */
    private static String classifyAlias(Set<String> left, Set<String> right) {
        AbstractHeap.Targets leftTargets = targets(left);
        AbstractHeap.Targets rightTargets = targets(right);
        return AbstractHeap.alias(leftTargets, rightTargets).name();
    }

    private static AbstractHeap.Targets targets(Set<String> locations) {
        if (locations.contains(UNKNOWN_LOCATION)) return AbstractHeap.Targets.unknownTop();
        AbstractHeap.Targets result = AbstractHeap.Targets.bottom();
        for (String location : locations) {
            try { result = result.join(AbstractHeap.Targets.of(AbstractHeap.Location.fromCanonical(canonicalRoot(location)))); }
            catch (RuntimeException malformed) { result = result.join(AbstractHeap.Targets.unknownTop()); }
        }
        return result;
    }

    private static String canonicalRoot(String value) {
        if (value.startsWith("local:") || value.startsWith("alloc:") || value.startsWith("alloc-instance:")) return value;
        return AbstractHeap.Location.local(value).canonical();
    }

    private static Map<String, Set<String>> freeze(Map<String, Set<String>> in) {
        Map<String, Set<String>> out = new TreeMap<>();
        in.forEach((k, v) -> out.put(k, Collections.unmodifiableSet(new TreeSet<>(v))));
        return Collections.unmodifiableMap(out);
    }

    private static Set<String> cyclicBlocks(Ir.Function function) {
        Map<String, Integer> state = new HashMap<>();
        Set<String> cyclic = new TreeSet<>();
        Deque<String> stack = new ArrayDeque<>();
        for (String block : function.blocks().keySet()) if (state.getOrDefault(block, 0) == 0)
            visit(block, function, state, stack, cyclic);
        return cyclic;
    }

    private static void visit(String block, Ir.Function function, Map<String, Integer> state,
                              Deque<String> stack, Set<String> cyclic) {
        state.put(block, 1); stack.push(block);
        for (String successor : function.successors(block)) {
            int s = state.getOrDefault(successor, 0);
            if (s == 0) visit(successor, function, state, stack, cyclic);
            else if (s == 1) {
                for (String member : stack) {
                    cyclic.add(member);
                    if (member.equals(successor)) break;
                }
            }
        }
        stack.pop(); state.put(block, 2);
    }
}
