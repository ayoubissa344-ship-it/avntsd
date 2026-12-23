package com.avntsd.contracts.analysis;

import com.avntsd.analysis.CxxControlEffects;

import java.util.*;

/** Contracts for closed-world dispatch and ordered exception-handler selection. */
public final class ControlEffectsContract {
    public static void main(String[] args) {
        var hierarchy=new CxxControlEffects.Hierarchy(List.of(
                new CxxControlEffects.ClassInfo("Base",null,Map.of("run","Base::run"),true,false),
                new CxxControlEffects.ClassInfo("Derived","Base",Map.of("run","Derived::run"),false,false),
                new CxxControlEffects.ClassInfo("Leaf","Derived",Map.of(),false,true)));
        var closed=hierarchy.resolveVirtual("Base","run",true);
        require(closed.complete() && closed.targets().equals(Set.of("Derived::run")),"closed-world override set");
        require(!hierarchy.resolveVirtual("Base","run",false).complete(),"open-world dispatch remains incomplete");
        var route=hierarchy.routeException("Leaf",List.of(new CxxControlEffects.Handler("Base","base"),new CxxControlEffects.Handler("...","all")),true);
        require(route.complete() && !route.escapes() && route.handlers().equals(List.of("base")),"first compatible base handler selected");
        var catchAll=hierarchy.routeException("Leaf",List.of(new CxxControlEffects.Handler("...","catch-all")),true);
        require(catchAll.complete() && catchAll.handlers().equals(List.of("catch-all")),"catch-all handler selected");
        var unknown=hierarchy.routeException("Unknown",List.of(new CxxControlEffects.Handler("Base","base")),true);
        require(!unknown.complete() && unknown.escapes(),"unknown dynamic exception type remains incomplete");
        var cycle=new CxxControlEffects.Hierarchy(List.of(
                new CxxControlEffects.ClassInfo("A","B",Map.of(),false,false),
                new CxxControlEffects.ClassInfo("B","A",Map.of(),false,false)));
        require(!cycle.issues().isEmpty(),"inheritance cycles invalidate hierarchy completeness");
        System.out.println("CONTROL EFFECTS CONTRACT PASS: 6 assertions");
    }
    private static void require(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
