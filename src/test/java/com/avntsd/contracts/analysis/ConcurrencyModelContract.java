package com.avntsd.contracts.analysis;

import com.avntsd.analysis.ConcurrencyModel;

import java.util.*;

/** Executable contracts for explicit happens-before and race classification. */
public final class ConcurrencyModelContract {
    public static void main(String[] args) {
        var mutexTrace=new ConcurrencyModel.TraceBuilder();
        mutexTrace.startThread("writer"); mutexTrace.startThread("reader");
        mutexTrace.lock("writer","m");
        var write=mutexTrace.access("writer",Set.of("shared"),ConcurrencyModel.Kind.WRITE,false,null,10,null);
        mutexTrace.unlock("writer","m");
        mutexTrace.lock("reader","m");
        var read=mutexTrace.access("reader",Set.of("shared"),ConcurrencyModel.Kind.READ,false,null,20,null);
        mutexTrace.unlock("reader","m");
        require(ConcurrencyModel.findRacesOrdered(List.of(write,read)).isEmpty(),"mutex release/acquire establishes happens-before");

        var raceTrace=new ConcurrencyModel.TraceBuilder();
        raceTrace.startThread("a"); raceTrace.startThread("b");
        var a=raceTrace.access("a",Set.of("shared"),ConcurrencyModel.Kind.WRITE,false,null,1,null);
        var b=raceTrace.access("b",Set.of("shared"),ConcurrencyModel.Kind.READ,false,null,2,null);
        require(ConcurrencyModel.findRacesOrdered(List.of(a,b)).size()==1,"unordered conflicting events report a race");

        var atomicTrace=new ConcurrencyModel.TraceBuilder();
        atomicTrace.startThread("producer"); atomicTrace.startThread("consumer");
        var publication=atomicTrace.access("producer",Set.of("flag"),ConcurrencyModel.Kind.WRITE,true,ConcurrencyModel.MemoryOrder.RELEASE,3,"flag");
        var observation=atomicTrace.access("consumer",Set.of("flag"),ConcurrencyModel.Kind.READ,true,ConcurrencyModel.MemoryOrder.ACQUIRE,4,"flag");
        require(ConcurrencyModel.findRacesOrdered(List.of(publication,observation)).isEmpty(),"release/acquire atomic pair is not a data race");
        var relaxedTrace=new ConcurrencyModel.TraceBuilder();
        relaxedTrace.startThread("producer"); relaxedTrace.startThread("consumer");
        var relaxedWrite=relaxedTrace.access("producer",Set.of("data"),ConcurrencyModel.Kind.WRITE,false,null,5,null);
        var relaxedRead=relaxedTrace.access("consumer",Set.of("data"),ConcurrencyModel.Kind.READ,false,null,6,null);
        require(ConcurrencyModel.findRacesOrdered(List.of(relaxedWrite,relaxedRead)).size()==1,"unrelated relaxed events do not invent synchronization");

        var spawnTrace=new ConcurrencyModel.TraceBuilder(); spawnTrace.startThread("main"); spawnTrace.spawn("main","worker");
        var worker=spawnTrace.access("worker",Set.of("x"),ConcurrencyModel.Kind.WRITE,false,null,7,null);
        spawnTrace.join("main","worker");
        var afterJoin=spawnTrace.access("main",Set.of("x"),ConcurrencyModel.Kind.READ,false,null,8,null);
        require(ConcurrencyModel.findRacesOrdered(List.of(worker,afterJoin)).isEmpty(),"thread join orders child completion before parent continuation");
        System.out.println("CONCURRENCY MODEL CONTRACT PASS: 5 assertions");
    }
    private static void require(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
