package com.avntsd.contracts.semantic;

import com.avntsd.semantic.AbstractHeap;
import com.avntsd.semantic.SemanticCore;

import java.util.*;

/** Contract tests for field/array derivation, allocation identity, and lifetime tracking. */
public final class AbstractHeapMemoryPathContract {
    public static void main(String[] args) {
        var state = AbstractHeap.State.empty().addressOf("root", AbstractHeap.Location.local("obj"));
        state = state.deriveField("left", "root", "left", false);
        state = state.deriveField("right", "root", "right", false);
        require(AbstractHeap.alias(state.pointers().get("left"), state.pointers().get("right")) == AbstractHeap.Alias.NO_ALIAS,
                "distinct ordinary fields must be disjoint");

        state = state.deriveIndex("left0", "left", 0);
        state = state.deriveIndex("left1", "left", 1);
        state = state.deriveIndex("leftAny", "left", null);
        require(AbstractHeap.alias(state.pointers().get("left0"), state.pointers().get("left1")) == AbstractHeap.Alias.NO_ALIAS,
                "distinct constant indices must be disjoint");
        require(AbstractHeap.alias(state.pointers().get("leftAny"), state.pointers().get("left0")) == AbstractHeap.Alias.MAY_ALIAS,
                "wildcard index must overlap a concrete index");

        state = state.allocateFresh("heap", "unit.cpp:12:4");
        require(state.lifetime("heap") == AbstractHeap.Lifetime.LIVE, "fresh allocation is live");
        state = state.deriveField("heapField", "heap", "value", false);
        state = state.store("heapField", AbstractHeap.Values.atom("17"));
        require(state.load("heapField").atoms().equals(Set.of("17")), "field-sensitive scalar store/load round trip");
        state = state.copyPointer("alias", "heap");
        require(state.deallocationValidity("heap")==AbstractHeap.DeallocationValidity.VALID, "fresh allocation may be deallocated");
        state = state.deallocate("heap");
        require(state.lifetime("heap") == AbstractHeap.Lifetime.FREED, "freed pointer is identified");
        require(state.lifetime("alias") == AbstractHeap.Lifetime.FREED, "deallocation propagates through aliases");
        require(state.lifetime("heapField") == AbstractHeap.Lifetime.FREED, "freed parent invalidates derived field pointer");
        var stackState=AbstractHeap.State.empty().addressOf("stack",AbstractHeap.Location.local("localValue"));
        require(stackState.deallocationValidity("stack")==AbstractHeap.DeallocationValidity.INVALID, "stack object must not be deallocated with delete");
        var summaryState=AbstractHeap.State.empty().allocate("summary","site.cpp:4:2");
        require(summaryState.deallocationValidity("summary")==AbstractHeap.DeallocationValidity.MAYBE, "summary allocation identity cannot prove delete target uniqueness");
        summaryState=summaryState.deallocate("summary");
        require(summaryState.lifetime("summary")==AbstractHeap.Lifetime.MAYBE_FREED, "summary allocation cannot claim one concrete instance was definitely freed");

        var unknown = AbstractHeap.State.empty().deallocate("external");
        require(unknown.lifetime("external") == AbstractHeap.Lifetime.UNKNOWN,
                "unknown deallocation target remains conservative");

        var semanticFunction = new com.avntsd.ir.Ir.Function("paths", List.of(), "entry",
                Map.of("entry", new com.avntsd.ir.Ir.Block("entry", List.of(
                        new com.avntsd.ir.Ir.HeapAddress("root", "record", new com.avntsd.ir.Ir.Loc(1,1)),
                        new com.avntsd.ir.Ir.HeapField("fieldA", "root", "a", false, new com.avntsd.ir.Ir.Loc(1,2)),
                        new com.avntsd.ir.Ir.HeapField("fieldB", "root", "b", false, new com.avntsd.ir.Ir.Loc(1,3)),
                        new com.avntsd.ir.Ir.HeapField("array", "root", "items", false, new com.avntsd.ir.Ir.Loc(1,4)),
                        new com.avntsd.ir.Ir.HeapIndex("indexA", "array", 0, new com.avntsd.ir.Ir.Loc(1,5)),
                        new com.avntsd.ir.Ir.HeapIndex("indexB", "array", 1, new com.avntsd.ir.Ir.Loc(1,6)),
                        new com.avntsd.ir.Ir.HeapField("unionA", "root", "x", true, new com.avntsd.ir.Ir.Loc(1,7)),
                        new com.avntsd.ir.Ir.HeapField("unionB", "root", "y", true, new com.avntsd.ir.Ir.Loc(1,8))),
                        new com.avntsd.ir.Ir.Return(new com.avntsd.expr.Expr.Num(0), new com.avntsd.ir.Ir.Loc(2,1)))),
                new com.avntsd.ir.Ir.Loc(1,1), Map.of(), com.avntsd.ir.Ir.ValueType.integer("int",32,true));
        var semantic = AbstractHeapSemanticCheck.analyze(semanticFunction);
        require(semantic, "semantic index must preserve field/index alias facts");
        System.out.println("ABSTRACT HEAP MEMORY PATH CONTRACT PASS: 18 assertions");
    }
    private static final class AbstractHeapSemanticCheck {
        static boolean analyze(com.avntsd.ir.Ir.Function function) {
            var model=SemanticCore.analyze(function);
            boolean fields=model.aliases().stream().anyMatch(f->f.left().equals("fieldA")&&f.right().equals("fieldB")&&f.relation().equals("NO_ALIAS"));
            boolean indices=model.aliases().stream().anyMatch(f->f.left().equals("indexA")&&f.right().equals("indexB")&&f.relation().equals("NO_ALIAS"));
            boolean unions=model.aliases().stream().anyMatch(f->f.left().equals("unionA")&&f.right().equals("unionB")&&f.relation().equals("MAY_ALIAS"));
            return fields && indices && unions;
        }
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
