package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import com.avntsd.util.Hashing;
import java.util.*;

/**
 * Build-compatible project memory analysis for uniquely resolved direct external calls.
 *
 * The abstract heap remains the value domain used by the analyzer. This class constructs
 * the corresponding interprocedural memory-use/definition graph, including CFG join nodes
 * for represented call-effect locations. It deliberately does not claim global-memory,
 * arbitrary-alias, indirect-call, or complete C++ ABI coverage.
 */
public final class ProjectMemorySsa {
    private ProjectMemorySsa() {}

    public record Result(Map<String, Absint.ModuleContext> contextsByIrPath,
                         Map<String,Object> report,
                         List<Map<String,Object>> evidenceNodes,
                         List<Map<String,Object>> evidenceEdges) {
        public Result {
            contextsByIrPath = Collections.unmodifiableMap(new TreeMap<>(contextsByIrPath));
            report = Collections.unmodifiableMap(new LinkedHashMap<>(report));
            evidenceNodes = List.copyOf(evidenceNodes);
            evidenceEdges = List.copyOf(evidenceEdges);
        }
        public Absint.ModuleContext contextFor(Ir.Module module) {
            Absint.ModuleContext context = contextsByIrPath.get(module.irPath());
            return context == null ? Absint.prepare(module) : context;
        }
    }

    private record CallSite(String id, ProjectFunctionIndex.Entry caller,
                            ProjectFunctionIndex.Entry target, String block,
                            int statementIndex, Ir.Call call,
                            InterproceduralMemoryEffects.Summary summary) {}
    private record MemoryEvent(String id, String callId, String functionId, String block,
                                int statementIndex, String locationId, String location,
                                String actual, String parameter, String path,
                                InterproceduralMemoryEffects.Kind kind, Long constantValue) {
        boolean definition() { return kind != InterproceduralMemoryEffects.Kind.READ; }
        String versionId() { return locationId + ":def:" + id.substring(Math.max(0, id.length() - 14)); }
    }
    private record FunctionLocation(String functionId, String locationId) {}

    public static Result analyze(Collection<Ir.Module> input) {
        List<Ir.Module> modules = input == null ? List.of() : input.stream()
                .sorted(Comparator.comparing(Ir.Module::sourceFile).thenComparing(Ir.Module::irPath)).toList();
        Map<String,Absint.ModuleContext> contexts = new TreeMap<>();
        Map<String,List<Ir.Module>> grouped = new TreeMap<>();
        List<Ir.Module> blocked = new ArrayList<>();
        for (Ir.Module module : modules) {
            Ir.BuildMetadata build = module.buildMetadata();
            if (!build.hasCompatibleBuildIdentity()) { blocked.add(module); continue; }
            String key = String.join("|", build.language(), build.standard(), build.targetAbi(),
                    build.compileFingerprint(), build.compiler(), build.compilerVersion());
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(module);
        }

        List<Map<String,Object>> groupRows = new ArrayList<>();
        List<Map<String,Object>> nodes = new ArrayList<>();
        List<Map<String,Object>> edges = new ArrayList<>();
        List<Map<String,Object>> summaryRows = new ArrayList<>();
        List<MemoryEvent> events = new ArrayList<>();
        Map<String,ProjectFunctionIndex.Entry> callerFunctions = new TreeMap<>();
        int crossCalls = 0, propagated = 0, incomplete = 0, summaryCount = 0;

        for (var groupEntry : grouped.entrySet()) {
            List<Ir.Module> groupModules = groupEntry.getValue().stream()
                    .sorted(Comparator.comparing(Ir.Module::sourceFile)).toList();
            ProjectFunctionIndex index = new ProjectFunctionIndex(groupModules);
            InterproceduralMemoryEffects.Result summaries = InterproceduralMemoryEffects.analyzeProject(groupModules);
            String groupId = "build-group:" + Hashing.sha256(groupEntry.getKey()).substring(0,16);
            Map<Ir.Module,Map<String,Absint.CrossTuCallEffect>> crossEffects = new IdentityHashMap<>();
            groupModules.forEach(module -> crossEffects.put(module, new TreeMap<>()));
            List<CallSite> callSites = new ArrayList<>();

            for (ProjectFunctionIndex.Entry callerEntry : index.entries()) {
                Ir.Function caller = callerEntry.function();
                for (var blockEntry : caller.blocks().entrySet()) {
                    String blockId = blockEntry.getKey();
                    List<Ir.Stmt> statements = blockEntry.getValue().stmts();
                    for (int statementIndex = 0; statementIndex < statements.size(); statementIndex++) {
                        Ir.Stmt statement = statements.get(statementIndex);
                        if (!(statement instanceof Ir.Call call) || call.calleeSymbol().isBlank()) continue;
                        ProjectFunctionIndex.Resolution resolution = index.resolve(call);
                        if (!resolution.resolved() || resolution.target().module() == callerEntry.module()) continue;
                        ProjectFunctionIndex.Entry targetEntry = resolution.target();
                        Ir.Function targetFunction = targetEntry.function();
                        CrossTuIdentity.SymbolIdentity symbol = new CrossTuIdentity.SymbolIdentity(
                                targetFunction.symbol(), targetFunction.linkage(),
                                targetEntry.module().buildMetadata().targetAbi(),
                                CrossTuIdentity.fromModule(targetEntry.module()).id());
                        if (!symbol.mergeableAcrossTranslationUnits()) continue;
                        CrossTuIdentity.CompatibilityResult compatibility = CrossTuIdentity.compare(
                                CrossTuIdentity.fromModule(callerEntry.module()), CrossTuIdentity.fromModule(targetEntry.module()));
                        if (compatibility.status() != CrossTuIdentity.Compatibility.COMPATIBLE) continue;
                        InterproceduralMemoryEffects.Summary summary = summaries.summaries().get(index.key(targetFunction));
                        if (summary == null) continue;

                        Absint.CrossTuCallEffect prior = crossEffects.get(callerEntry.module()).putIfAbsent(
                                call.calleeSymbol(), new Absint.CrossTuCallEffect(targetFunction, summary,
                                targetEntry.module().sourceFile()));
                        if (prior != null && !prior.function().symbol().equals(targetFunction.symbol())) continue;

                        String callId = "memory-call:" + Hashing.sha256(callerEntry.id()+"|"+blockId+"|"+statementIndex+"|"+call.calleeSymbol()).substring(0,18);
                        callSites.add(new CallSite(callId, callerEntry, targetEntry, blockId, statementIndex, call, summary));
                        callerFunctions.put(callerEntry.id(), callerEntry);
                        nodes.add(obj("id",callId,"type","cross-tu-memory-call",
                                "status",summary.complete()?"SUMMARY_AVAILABLE":"SUMMARY_INCOMPLETE",
                                "caller",callerEntry.id(),"target",targetEntry.id(),"symbol",call.calleeSymbol(),
                                "sourceBlock",blockId,"statementIndex",statementIndex));
                        edges.add(obj("from",callId,"to",groupId,"relation","VALIDATED_UNDER_COMPATIBLE_BUILD"));
                        edges.add(obj("from",callId,"to",tuNodeId(targetEntry.module()),"relation","TARGET_TRANSLATION_UNIT"));
                        crossCalls++;
                        if (!summary.complete()) {
                            incomplete++;
                            String havocId = callId + ":havoc";
                            nodes.add(obj("id",havocId,"type","memory-havoc","status","APPLIED_TO_ABSTRACT_HEAP",
                                    "reason",summary.reason().isBlank()?"incomplete target summary":summary.reason()));
                            edges.add(obj("from",havocId,"to",callId,"relation","CONSERVATIVE_UNKNOWN_EFFECT"));
                            events.add(new MemoryEvent(havocId,callId,callerEntry.id(),blockId,statementIndex,
                                    unknownLocationId(callerEntry),"UNKNOWN_MEMORY_REGION","*","*","[*]",
                                    InterproceduralMemoryEffects.Kind.UNKNOWN,null));
                            continue;
                        }
                        List<String> effects = summary.effects().stream()
                                .map(InterproceduralMemoryEffects.Effect::display).sorted().toList();
                        if (!effects.isEmpty()) propagated++;
                        for (InterproceduralMemoryEffects.Effect effect : summary.effects()) {
                            int parameterIndex = targetFunction.params().indexOf(effect.parameter());
                            if (parameterIndex < 0 || parameterIndex >= call.args().size()) {
                                addUnmappedEvent(nodes,edges,events,callId,callerEntry,blockId,statementIndex,effect,"formal parameter is absent from call signature");
                                continue;
                            }
                            Expr actualExpression = call.args().get(parameterIndex);
                            if (!(actualExpression instanceof Expr.Var actual)) {
                                addUnmappedEvent(nodes,edges,events,callId,callerEntry,blockId,statementIndex,effect,
                                        "actual pointer argument is not a supported variable expression: "+Expr.show(actualExpression));
                                continue;
                            }
                            String location = callerEntry.id()+"::"+actual.name()+effect.path();
                            String locationId = "memory-location:"+Hashing.sha256(location).substring(0,16);
                            String eventId = "memory-effect:"+Hashing.sha256(callId+"|"+effect.display()+"|"+actual.name()).substring(0,22);
                            events.add(new MemoryEvent(eventId,callId,callerEntry.id(),blockId,statementIndex,
                                    locationId,location,actual.name(),effect.parameter(),effect.path(),effect.kind(),effect.constantWriteValue()));
                            nodes.add(obj("id",locationId,"type","memory-location","scope","CALLER_LOCAL_OR_PARAMETER_MAY_ALIAS",
                                    "identity",location,"status","ABSTRACT_LOCATION"));
                        }
                        summaryRows.add(obj("id","memory-summary:"+Hashing.sha256(index.key(targetFunction)).substring(0,16),
                                "caller",callerEntry.id(),"target",targetEntry.id(),"targetFunction",targetFunction.name(),
                                "complete",summary.complete(),"effects",effects,"callSite",callId));
                        summaryCount++;
                    }
                }
            }
            for (Ir.Module module : groupModules) {
                Absint.ModuleContext base = Absint.prepare(module);
                contexts.put(module.irPath(),new Absint.ModuleContext(base.summaries(),base.functions(),crossEffects.get(module)));
            }
            Map<String,Object> graphCounts = emitMemorySsaForGroup(groupModules,callSites,events,nodes,edges);
            groupRows.add(obj("id",groupId,"translationUnits",groupModules.stream().map(Ir.Module::sourceFile).sorted().toList(),
                    "memberCount",groupModules.size(),"crossTuCallSites",callSites.size(),
                    "memoryDefs",graphCounts.get("memoryDefs"),"memoryUses",graphCounts.get("memoryUses"),
                    "memoryPhis",graphCounts.get("memoryPhis"),
                    "targetAbi",groupModules.getFirst().buildMetadata().targetAbi(),
                    "languageStandard",groupModules.getFirst().buildMetadata().standard(),
                    "compileFingerprint",groupModules.getFirst().buildMetadata().compileFingerprint()));
            nodes.add(obj("id",groupId,"type","compatible-build-group","status","COMPATIBLE"));
        }
        for (Ir.Module module : blocked) contexts.put(module.irPath(),Absint.prepare(module));
        for (Ir.Module module : modules) {
            CrossTuIdentity.TranslationUnit identity = CrossTuIdentity.fromModule(module);
            nodes.add(obj("id",tuNodeId(module),"type","translation-unit-identity",
                    "status",identity.hasCompatibleBuildMetadata()?"BUILD_IDENTITY_AVAILABLE":"INDETERMINATE",
                    "sourcePath",module.sourceFile(),"sourceSha256",module.buildMetadata().sourceSha256().isBlank()?"UNKNOWN":module.buildMetadata().sourceSha256()));
        }
        int eligible = modules.size()-blocked.size();
        String state = crossCalls > 0 ? "INTEGRATED_CROSS_TU_POINTER_EFFECTS"
                : eligible > 0 ? "BUILD_COMPATIBILITY_READY_NO_CROSS_TU_CALLS"
                : modules.isEmpty() ? "NO_TRANSLATION_UNITS" : "BLOCKED_BY_MISSING_BUILD_METADATA";
        int defs = sum(groupRows,"memoryDefs"), uses = sum(groupRows,"memoryUses"), phis = sum(groupRows,"memoryPhis");
        Map<String,Object> report = obj("state",state,"scope","CROSS_TU_CANONICAL_EXTERNAL_CALL_POINTER_PARAMETER_EFFECTS",
                "translationUnits",modules.size(),"eligibleTranslationUnits",eligible,"blockedTranslationUnits",blocked.size(),
                "compatibleBuildGroups",groupRows.size(),"buildGroups",groupRows,"summariesComputed",summaryCount,
                "summaries",summaryRows,"crossTuResolvedCalls",crossCalls,"crossTuEffectsPropagated",propagated,
                "incompleteSummaries",incomplete,"memoryDefs",defs,"memoryUses",uses,"memoryPhis",phis,
                "scanStateApplied",true,"memorySsaIntegrated",crossCalls>0,
                "memorySsaModel","CALL_EFFECT_MEMORY_SSA_WITH_CFG_PHI",
                "cfgJoinModel","per-location reaching-definition dataflow with explicit phi nodes at represented CFG joins",
                "limitations",List.of(
                        "Only canonical externally linked direct calls between exact build-compatible translation units are integrated.",
                        "Memory SSA is currently restricted to pointer-parameter effects exposed by these calls; ordinary source loads/stores are represented in the abstract heap but not yet globally renamed into this project graph.",
                        "Global variables, arbitrary alias sets, indirect calls, linker interposition, complete ODR rules and all C++ ABI semantics remain conservative or unsupported.",
                        "Phi nodes describe joins for represented call-effect locations; they do not add path sensitivity to the interval domain itself.",
                        "Incomplete summaries or non-variable pointer arguments cause abstract-heap havoc rather than guessed transfer."));
        return new Result(contexts,report,nodes,edges);
    }

    private static Map<String,Object> emitMemorySsaForGroup(List<Ir.Module> modules,List<CallSite> sites,
            List<MemoryEvent> allEvents,List<Map<String,Object>> nodes,List<Map<String,Object>> edges) {
        Map<String,ProjectFunctionIndex.Entry> functions = new TreeMap<>();
        sites.forEach(site -> functions.put(site.caller().id(),site.caller()));
        Map<FunctionLocation,List<MemoryEvent>> byFunctionLocation = new TreeMap<>(Comparator
                .comparing(FunctionLocation::functionId).thenComparing(FunctionLocation::locationId));
        for (MemoryEvent event : allEvents) if (functions.containsKey(event.functionId()))
            byFunctionLocation.computeIfAbsent(new FunctionLocation(event.functionId(),event.locationId()),ignored->new ArrayList<>()).add(event);
        int defs=0,uses=0,phis=0;
        for (var entry : byFunctionLocation.entrySet()) {
            ProjectFunctionIndex.Entry functionEntry = functions.get(entry.getKey().functionId());
            Ir.Function function = functionEntry.function();
            List<MemoryEvent> locationEvents = entry.getValue().stream()
                    .sorted(Comparator.comparing(MemoryEvent::block).thenComparingInt(MemoryEvent::statementIndex).thenComparing(MemoryEvent::id)).toList();
            Map<String,List<MemoryEvent>> byBlock = new TreeMap<>();
            locationEvents.forEach(event->byBlock.computeIfAbsent(event.block(),ignored->new ArrayList<>()).add(event));
            Map<String,Set<String>> predecessors = predecessors(function);
            Map<String,Set<String>> out = new TreeMap<>();
            function.blocks().keySet().forEach(block->out.put(block,new TreeSet<>()));
            String initial = entry.getKey().locationId()+":v0";
            int limit = Math.max(64,function.blocks().size()*Math.max(16,locationEvents.size()+4));
            boolean changed=true; int iteration=0;
            while(changed && iteration++<limit) {
                changed=false;
                for(String block:function.blocks().keySet().stream().sorted().toList()) {
                    Set<String> in = new TreeSet<>();
                    if(block.equals(function.entry())) in.add(initial);
                    for(String pred:predecessors.getOrDefault(block,Set.of())) in.addAll(out.getOrDefault(pred,Set.of()));
                    List<MemoryEvent> blockEvents = byBlock.getOrDefault(block,List.of());
                    Set<String> current = in.size()>1
                            ? new TreeSet<>(Set.of(entry.getKey().locationId()+":phi:"+safe(block)))
                            : new TreeSet<>(in);
                    for(MemoryEvent event:blockEvents) if(event.definition())
                        current = new TreeSet<>(Set.of(event.versionId()));
                    if(!current.equals(out.get(block))){out.put(block,current);changed=true;}
                }
            }
            if(changed) {
                String id="memory-ssa-incomplete:"+Hashing.sha256(functionEntry.id()+"|"+entry.getKey().locationId()).substring(0,16);
                nodes.add(obj("id",id,"type","memory-ssa-diagnostic","status","INCONCLUSIVE","reason","CFG reaching-definition iteration exceeded its deterministic bound"));
            }
            nodes.add(obj("id",initial,"type","memory-version","version",0,"status","INITIAL_UNKNOWN"));
            edges.add(obj("from",initial,"to",entry.getKey().locationId(),"relation","VERSION_OF"));
            for(String block:function.blocks().keySet().stream().sorted().toList()) {
                Set<String> in = new TreeSet<>();
                if(block.equals(function.entry())) in.add(initial);
                for(String pred:predecessors.getOrDefault(block,Set.of())) in.addAll(out.getOrDefault(pred,Set.of()));
                if(in.isEmpty()) continue;
                String current;
                if(in.size()>1) {
                    current=entry.getKey().locationId()+":phi:"+safe(block);
                    nodes.add(obj("id",current,"type","memory-phi","status","JOIN","block",block,
                            "incomingVersions",in,"location",entry.getKey().locationId()));
                    edges.add(obj("from",current,"to",entry.getKey().locationId(),"relation","VERSION_OF"));
                    for(String source:in) edges.add(obj("from",current,"to",source,"relation","PHI_INPUT"));
                    phis++;
                } else current=in.iterator().next();
                for(MemoryEvent event:byBlock.getOrDefault(block,List.of())) {
                    if(!event.definition()) {
                        nodes.add(obj("id",event.id(),"type","memory-use","status","APPLIED_TO_ABSTRACT_HEAP",
                                "kind",event.kind().name(),"path",event.path(),"argument",event.actual(),"block",block));
                        edges.add(obj("from",event.id(),"to",current,"relation","USES_MEMORY_VERSION"));
                        edges.add(obj("from",event.id(),"to",event.callId(),"relation","EFFECT_OF_CALL"));
                        uses++;
                    } else {
                        String version=event.versionId();
                        String status=event.kind()==InterproceduralMemoryEffects.Kind.WRITE?"DEFINED": "HAVOC";
                        nodes.add(obj("id",event.id(),"type",event.kind()==InterproceduralMemoryEffects.Kind.UNKNOWN?"memory-havoc":"memory-def",
                                "status","APPLIED_TO_ABSTRACT_HEAP","kind",event.kind().name(),"path",event.path(),
                                "argument",event.actual(),"defines",version,
                                "constantWriteValue",event.constantValue()==null?"UNKNOWN":event.constantValue()));
                        nodes.add(obj("id",version,"type","memory-version","status",status,"versionOf",entry.getKey().locationId()));
                        edges.add(obj("from",version,"to",entry.getKey().locationId(),"relation","VERSION_OF"));
                        edges.add(obj("from",version,"to",current,"relation","PREVIOUS_MEMORY_VERSION"));
                        edges.add(obj("from",event.id(),"to",version,"relation","PRODUCES_MEMORY_VERSION"));
                        edges.add(obj("from",event.id(),"to",event.callId(),"relation","EFFECT_OF_CALL"));
                        current=version; defs++;
                    }
                }
            }
        }
        return obj("memoryDefs",defs,"memoryUses",uses,"memoryPhis",phis);
    }

    private static Map<String,Set<String>> predecessors(Ir.Function function) {
        Map<String,Set<String>> result=new TreeMap<>();
        function.blocks().keySet().forEach(block->result.put(block,new TreeSet<>()));
        for(String source:function.blocks().keySet()) for(String target:function.successors(source))
            result.computeIfAbsent(target,ignored->new TreeSet<>()).add(source);
        return result;
    }

    private static void addUnmappedEvent(List<Map<String,Object>> nodes,List<Map<String,Object>> edges,
            List<MemoryEvent> events,String callId,ProjectFunctionIndex.Entry caller,String block,int index,
            InterproceduralMemoryEffects.Effect effect,String reason) {
        String location="UNKNOWN_MEMORY_REGION";
        String locationId=unknownLocationId(caller);
        String id="memory-effect-unmapped:"+Hashing.sha256(callId+"|"+effect.display()+"|"+reason).substring(0,18);
        nodes.add(obj("id",id,"type","memory-effect-unmapped","status","CONSERVATIVE_HAVOC_REQUIRED",
                "effect",effect.display(),"reason",reason));
        edges.add(obj("from",id,"to",callId,"relation","MAPPING_FAILED"));
        events.add(new MemoryEvent(id,callId,caller.id(),block,index,locationId,location,"*","*","[*]",
                InterproceduralMemoryEffects.Kind.UNKNOWN,null));
    }

    private static String unknownLocationId(ProjectFunctionIndex.Entry entry) {
        return "memory-location:"+Hashing.sha256(entry.id()+"::UNKNOWN_MEMORY_REGION").substring(0,16);
    }
    private static String tuNodeId(Ir.Module module) {
        return "translation-unit:"+Hashing.sha256(module.sourceFile()).substring(0,16);
    }
    private static String safe(String value) { return value.replaceAll("[^A-Za-z0-9_.-]","_"); }
    private static int sum(List<Map<String,Object>> rows,String key) {
        return rows.stream().mapToInt(row->((Number)row.getOrDefault(key,0)).intValue()).sum();
    }
    private static Map<String,Object> obj(Object... pairs) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) result.put(pairs[i].toString(),pairs[i+1]);
        return result;
    }
}
